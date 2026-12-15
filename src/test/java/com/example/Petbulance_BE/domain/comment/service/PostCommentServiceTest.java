package com.example.Petbulance_BE.domain.comment.service;

import com.example.Petbulance_BE.domain.board.repository.BoardRepository;
import com.example.Petbulance_BE.domain.comment.dto.response.PostCommentResDto;
import com.example.Petbulance_BE.domain.comment.entity.PostComment;
import com.example.Petbulance_BE.domain.comment.repository.PostCommentCountRepository;
import com.example.Petbulance_BE.domain.comment.repository.PostCommentRepository;
import com.example.Petbulance_BE.domain.device.repository.DeviceJpaRepository;
import com.example.Petbulance_BE.domain.notification.service.NotificationService;
import com.example.Petbulance_BE.domain.post.dto.request.CreatePostCommentReqDto;
import com.example.Petbulance_BE.domain.post.entity.Post;
import com.example.Petbulance_BE.domain.post.repository.PostRepository;
import com.example.Petbulance_BE.domain.recent.service.RecentService;
import com.example.Petbulance_BE.domain.user.entity.Users;
import com.example.Petbulance_BE.domain.user.repository.UsersJpaRepository;
import com.example.Petbulance_BE.global.common.error.exception.CustomException;
import com.example.Petbulance_BE.global.common.error.exception.ErrorCode;
import com.example.Petbulance_BE.global.common.s3.S3Service;
import com.example.Petbulance_BE.global.firebase.FcmService;
import com.example.Petbulance_BE.global.util.UserUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.AssertionsForClassTypes.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PostCommentServiceTest {

    private static final long POST_ID = 1L;
    private static final String COMMENT_WRITER_ID = "comment-writer-id";
    private static final String POST_WRITER_ID = "post-writer-id";

    @InjectMocks
    private PostCommentService postCommentService;

    @Mock
    private PostRepository postRepository;

    @Mock
    private PostCommentRepository postCommentRepository;

    @Mock
    private UsersJpaRepository usersJpaRepository;

    @Mock
    private PostCommentCountRepository postCommentCountRepository;

    // 댓글 작성 시 게시글 작성자에게 알림을 보내는 경로에서 사용된다. 단위 테스트에서는 호출 여부만 격리한다.
    @Mock
    private BoardRepository boardRepository;
    @Mock
    private RecentService recentService;
    @Mock
    private S3Service s3Service;
    @Mock
    private NotificationService notificationService;
    @Mock
    private DeviceJpaRepository deviceJpaRepository;
    @Mock
    private FcmService fcmService;

    private MockedStatic<UserUtil> userUtil;

    @BeforeEach
    void setUp() {
        userUtil = mockStatic(UserUtil.class);
    }

    @AfterEach
    void tearDown() {
        userUtil.close();
    }

    /** 현재 사용자를 지정한 사용자로 고정한다. */
    private void loginAs(Users user) {
        userUtil.when(UserUtil::getCurrentUser).thenReturn(user);
    }

    /** 게시글 작성자가 {@link #POST_WRITER_ID}인 게시글 mock. */
    private Post postWrittenByOther() {
        Post post = mock(Post.class);
        Users postWriter = mock(Users.class);
        given(postWriter.getId()).willReturn(POST_WRITER_ID);
        given(post.getUser()).willReturn(postWriter);
        return post;
    }

    @Test
    @DisplayName("상위 댓글 작성 후 댓글 수 증가 확인")
    void createParentCommentAndCheckCount() {
        // given
        Post mockPost = postWrittenByOther();
        Users mockUser = mock(Users.class);  // 댓글 작성자 mock
        loginAs(mockUser);

        given(postRepository.findById(anyLong())).willReturn(Optional.of(mockPost));

        // 상위 댓글 DTO 생성
        CreatePostCommentReqDto dto = new CreatePostCommentReqDto(
                "상위 댓글 내용", null, null, "이미지 url", false
        );

        // 상위 댓글 저장되는 객체
        PostComment savedComment = PostComment.builder()
                .post(mockPost)
                .user(mockUser)
                .content(dto.getContent())
                .parent(null)
                .mentionUser(null)
                .isSecret(dto.getIsSecret())
                .imageUrl(dto.getImageUrl())
                .build();

        // 댓글 수 증가 mock (1로 증가)
        given(postCommentCountRepository.increase(anyLong())).willReturn(1);

        // 댓글 저장 mock
        given(postCommentRepository.save(any(PostComment.class))).willReturn(savedComment);

        // when
        PostCommentResDto resDto = postCommentService.createPostComment(POST_ID, dto);

        // then
        assertThat(resDto.getContent()).isEqualTo(dto.getContent());
        assertThat(resDto.isSecret()).isEqualTo(dto.getIsSecret());
        assertThat(resDto.getImageUrl()).isEqualTo(dto.getImageUrl());
        assertThat(resDto.getParentId()).isNull();
        assertThat(resDto.getMentionUserNickname()).isNull();

        // 댓글 수 증가 확인 (1회 호출)
        verify(postCommentCountRepository, times(1)).increase(anyLong());
        verify(postCommentRepository, times(1)).save(any(PostComment.class));
        // 게시글 작성자에게 알림이 저장된다
        verify(notificationService, times(1))
                .createNotification(any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("하위 댓글 작성 후 댓글 수 증가 확인")
    void createChildCommentAndCheckCount() {
        // given
        Post mockPost = postWrittenByOther();
        Users mockWriter = mock(Users.class);  // 댓글 작성자 mock
        given(mockWriter.getId()).willReturn(COMMENT_WRITER_ID);
        loginAs(mockWriter);

        Users mentionedUser = Users.builder()
                .id(UUID.randomUUID().toString())
                .nickname("mentionedUser")
                .build();  // 멘션된 유저

        // 상위 댓글 (작성자 본인의 댓글이라 답글 알림은 보내지 않는다)
        PostComment parentComment = PostComment.builder()
                .id(100L)
                .post(mockPost)
                .user(mockWriter)
                .content("상위 댓글 내용")
                .build();

        // 하위 댓글 DTO 생성
        CreatePostCommentReqDto dto = new CreatePostCommentReqDto(
                "하위 댓글 내용", parentComment.getId(), mentionedUser.getNickname(), "image-url.jpg", false
        );

        // 게시글, 상위 댓글 조회 mock
        given(postRepository.findById(anyLong())).willReturn(Optional.of(mockPost));
        given(postCommentRepository.findById(parentComment.getId())).willReturn(Optional.of(parentComment));
        given(usersJpaRepository.findByNickname(mentionedUser.getNickname())).willReturn(Optional.of(mentionedUser));

        // 하위 댓글 저장되는 객체
        PostComment savedComment = PostComment.builder()
                .post(mockPost)
                .user(mockWriter)
                .content(dto.getContent())
                .parent(parentComment)
                .mentionUser(mentionedUser)
                .isSecret(dto.getIsSecret())
                .imageUrl(dto.getImageUrl())
                .build();

        // 댓글 수 증가 mock (2로 증가)
        given(postCommentCountRepository.increase(anyLong())).willReturn(2);

        // 댓글 저장 mock
        given(postCommentRepository.save(any(PostComment.class))).willReturn(savedComment);

        // when
        PostCommentResDto resDto = postCommentService.createPostComment(POST_ID, dto);

        // then
        assertThat(resDto.getContent()).isEqualTo(dto.getContent());
        assertThat(resDto.getParentId()).isEqualTo(parentComment.getId());
        assertThat(resDto.getMentionUserNickname()).isEqualTo(mentionedUser.getNickname());
        assertThat(resDto.getImageUrl()).isEqualTo(dto.getImageUrl());
        assertThat(resDto.isSecret()).isEqualTo(dto.getIsSecret());

        // 댓글 수 증가 확인 (1회 호출)
        verify(postCommentCountRepository, times(1)).increase(anyLong());
        verify(postCommentRepository, times(1)).save(any(PostComment.class));
    }

    @Test
    @DisplayName("게시글이 존재하지 않으면 예외 발생")
    void createComment_PostNotFound() {
        // given
        CreatePostCommentReqDto dto = new CreatePostCommentReqDto(
                "댓글 내용", null, null, null, false
        );

        // 게시글 ID 999L은 존재하지 않음
        given(postRepository.findById(999L)).willReturn(Optional.empty());

        // when & then
        assertThatThrownBy(() -> postCommentService.createPostComment(999L, dto))
                .isInstanceOf(CustomException.class)
                .hasMessage(ErrorCode.POST_NOT_FOUND.getMessage());

        verify(postRepository, times(1)).findById(999L);
        verifyNoInteractions(postCommentRepository, usersJpaRepository);
    }

    @Test
    @DisplayName("존재하지 않는 멘션 사용자면 예외 발생")
    void createComment_InvalidMentionUser() {
        // given
        Post mockPost = mock(Post.class);
        Users mockUser = mock(Users.class);
        PostComment parentComment = PostComment.builder()
                .id(10L)
                .post(mockPost)
                .user(mockUser)
                .content("부모 댓글")
                .build();

        CreatePostCommentReqDto dto = new CreatePostCommentReqDto(
                "멘션 테스트 댓글", parentComment.getId(), "ghostUser", null, false
        );

        given(postRepository.findById(anyLong())).willReturn(Optional.of(mockPost));
        given(postCommentRepository.findById(parentComment.getId())).willReturn(Optional.of(parentComment));
        given(usersJpaRepository.findByNickname("ghostUser")).willReturn(Optional.empty());

        // when & then
        assertThatThrownBy(() -> postCommentService.createPostComment(POST_ID, dto))
                .isInstanceOf(CustomException.class)
                .hasMessage(ErrorCode.INVALID_MENTION_USER.getMessage());

        verify(postRepository, times(1)).findById(POST_ID);
        verify(postCommentRepository, times(1)).findById(parentComment.getId());
        verify(usersJpaRepository, times(1)).findByNickname("ghostUser");
    }

    /** 작성자가 {@link #COMMENT_WRITER_ID}이고 {@link #POST_ID} 게시글에 달린, 삭제되지 않은 댓글 mock. */
    private PostComment commentByWriter(Users writer) {
        PostComment comment = mock(PostComment.class);
        Post post = mock(Post.class);
        lenient().when(post.getId()).thenReturn(POST_ID);
        lenient().when(comment.getUser()).thenReturn(writer);
        lenient().when(comment.getPost()).thenReturn(post);
        lenient().when(comment.getDeleted()).thenReturn(false);
        return comment;
    }

    private Users loggedInCommentWriter() {
        Users writer = mock(Users.class);
        given(writer.getId()).willReturn(COMMENT_WRITER_ID);
        loginAs(writer);
        return writer;
    }

    @Test
    @DisplayName("삭제할 댓글이 자식 있으면, 삭제 표시만 한다.")
    void deleteShouldMarkDeletedIfHasChildren() {
        // given
        Long commentId = 1L;
        PostComment postComment = commentByWriter(loggedInCommentWriter());

        given(postCommentRepository.findById(commentId)).willReturn(Optional.of(postComment));

        // 상위 댓글은 자기 자신도 parent로 세므로, 실제 자식이 있으면 count가 1을 넘는다
        given(postCommentRepository.countByParent(postComment)).willReturn(2L);

        // when
        postCommentService.deletePostComment(commentId);

        // then
        verify(postComment).delete(); // 삭제 표시만 되었는지 확인
        verify(postCommentRepository, never()).delete(postComment); // 실제 삭제는 하지 않음
        verify(postCommentCountRepository).decrease(POST_ID);
    }

    @Test
    @DisplayName("하위 댓글이 삭제되고, 삭제되지 않은 부모면, 하위 댓글만 삭제한다.")
    void deleteShouldDeleteChildOnlyIfNotDeletedParent() {
        // given
        Long commentId = 1L;
        Long parentCommentId = 2L;
        Users writer = loggedInCommentWriter();

        PostComment parentComment = commentByWriter(writer); // 부모 댓글은 삭제되지 않음
        given(parentComment.getId()).willReturn(parentCommentId);

        PostComment postComment = commentByWriter(writer);   // 하위 댓글
        given(postComment.getParent()).willReturn(parentComment);

        given(postCommentRepository.findById(commentId)).willReturn(Optional.of(postComment));
        given(postCommentRepository.countByParent(postComment)).willReturn(0L); // 자식댓글이 없음
        given(postCommentRepository.findById(parentCommentId)).willReturn(Optional.of(parentComment));

        // when
        postCommentService.deletePostComment(commentId); // 하위 댓글 삭제 시도

        // then
        verify(postCommentRepository).delete(postComment); // 하위 댓글은 삭제됨
        verify(postCommentRepository, never()).delete(parentComment); // 부모 댓글은 삭제되지 않음
    }

    @Test
    @DisplayName("하위 댓글이 삭제되고, 삭제된 부모면, 재귀적으로 모두 삭제한다.")
    void deleteShouldDeleteAllRecursivelyIfDeletedParent() {
        // given
        Long commentId = 1L;
        Long parentCommentId = 2L;
        Users writer = loggedInCommentWriter();

        // 부모 댓글 (이미 삭제 표시된 상태, root)
        PostComment parentPostComment = commentByWriter(writer);
        given(parentPostComment.getId()).willReturn(parentCommentId);
        given(parentPostComment.getDeleted()).willReturn(true);
        given(parentPostComment.isRoot()).willReturn(true);

        // 하위 댓글 (root가 아님)
        PostComment postComment = commentByWriter(writer);
        given(postComment.isRoot()).willReturn(false);
        given(postComment.getParent()).willReturn(parentPostComment);

        given(postCommentRepository.findById(commentId)).willReturn(Optional.of(postComment));
        given(postCommentRepository.countByParent(postComment)).willReturn(0L); // 자식 댓글이 없음
        given(postCommentRepository.findById(parentCommentId)).willReturn(Optional.of(parentPostComment));
        given(postCommentRepository.countByParent(parentPostComment)).willReturn(0L); // 부모 댓글에 남은 자식 없음

        // when
        postCommentService.deletePostComment(commentId); // 하위 댓글 삭제 시도

        // then
        verify(postCommentRepository).delete(postComment); // 하위 댓글은 삭제됨
        verify(postCommentRepository).delete(parentPostComment); // 부모 댓글도 삭제됨
    }

    @Test
    @DisplayName("다른 사람이 쓴 댓글을 삭제하려 하면 예외 발생")
    void deleteByNonWriterIsForbidden() {
        // given
        Long commentId = 1L;
        Users writer = mock(Users.class);
        given(writer.getId()).willReturn(COMMENT_WRITER_ID);
        PostComment postComment = commentByWriter(writer);

        Users stranger = mock(Users.class);
        given(stranger.getId()).willReturn("stranger-id");
        loginAs(stranger);

        given(postCommentRepository.findById(commentId)).willReturn(Optional.of(postComment));

        // when & then
        assertThatThrownBy(() -> postCommentService.deletePostComment(commentId))
                .isInstanceOf(CustomException.class)
                .hasMessage(ErrorCode.FORBIDDEN_COMMENT_ACCESS.getMessage());

        verify(postCommentRepository, never()).delete(any(PostComment.class));
        verifyNoInteractions(postCommentCountRepository);
    }

}
