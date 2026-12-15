package com.example.Petbulance_BE.domain.post.service;

import com.example.Petbulance_BE.domain.board.repository.BoardRepository;
import com.example.Petbulance_BE.domain.dashboard.service.DashboardMetricRedisService;
import com.example.Petbulance_BE.domain.post.dto.request.CreatePostReqDto;
import com.example.Petbulance_BE.domain.post.dto.response.CreatePostResDto;
import com.example.Petbulance_BE.domain.post.entity.Post;
import com.example.Petbulance_BE.domain.post.entity.PostImage;
import com.example.Petbulance_BE.domain.post.repository.PostImageRepository;
import com.example.Petbulance_BE.domain.post.repository.PostRepository;
import com.example.Petbulance_BE.domain.post.type.Topic;
import com.example.Petbulance_BE.global.common.error.exception.CustomException;
import com.example.Petbulance_BE.global.common.error.exception.ErrorCode;
import com.example.Petbulance_BE.global.common.s3.S3Service;
import com.example.Petbulance_BE.global.common.type.AnimalType;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("PostService테스트")
class PostServiceTest {

    @InjectMocks
    private PostService postService;

    @Mock
    private PostRepository postRepository;

    @Mock
    private BoardRepository boardRepository;

    @Mock
    private PostImageRepository postImageRepository;

    @Mock
    private S3Service s3Service;

    @Mock
    private DashboardMetricRedisService dashboardMetricRedisService;

    @Test
    @DisplayName("게시글 생성 시 이미지 1개 첨부일 때 정상 저장")
    void createPostWithOneImage() {
        // given
        String imageUrl = "https://cdn.example.com/image1.jpg";
        List<String> imageUrls = List.of(imageUrl);

        CreatePostReqDto dto = new CreatePostReqDto(
                AnimalType.AMPHIBIAN, Topic.DAILY, "제목", "내용", imageUrls
        );

        Post post = Post.builder()
                .topic(Topic.HEALTH)
                .animalType(AnimalType.AMPHIBIAN)
                .title("제목")
                .content("내용")
                .imageNum(1)
                .build();

        given(postRepository.save(any(Post.class))).willReturn(post);
        // 이미지는 S3에 실제로 올라가 있는지 확인한 뒤에만 저장된다
        given(s3Service.extractKeyFromUrl(imageUrl)).willReturn("image1.jpg");
        given(s3Service.doesObjectExist("image1.jpg")).willReturn(true);

        // when
        CreatePostResDto result = postService.createPost(dto);

        // then
        verify(postImageRepository, times(1)).save(any(PostImage.class)); // 1번 호출 검증
        assertThat(result.getImageUrls().size()).isEqualTo(1);
    }

    @Test
    @DisplayName("게시글 생성 시 S3에 없는 이미지가 포함되면 예외 발생 및 이미지 저장 안 됨")
    void createPostWithMissingS3Image() {
        // given
        String imageUrl = "https://cdn.example.com/missing.jpg";
        CreatePostReqDto dto = new CreatePostReqDto(
                AnimalType.AMPHIBIAN, Topic.DAILY, "제목", "내용", List.of(imageUrl)
        );

        given(postRepository.save(any(Post.class))).willReturn(Post.builder().imageNum(1).build());
        given(s3Service.extractKeyFromUrl(imageUrl)).willReturn("missing.jpg");
        given(s3Service.doesObjectExist("missing.jpg")).willReturn(false);

        // when
        CustomException ex = assertThrows(CustomException.class, () -> postService.createPost(dto));

        // then
        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.FAIL_IMAGE_UPLOAD);
        verify(postImageRepository, never()).save(any(PostImage.class));
    }

    @Test
    @DisplayName("게시글 생성 시 이미지 0개 첨부일 때 정상 저장")
    void createPostWithZeroImage() {
        // given
        List<String> imageUrls = List.of();

        CreatePostReqDto dto = new CreatePostReqDto(
                AnimalType.AMPHIBIAN, Topic.DAILY, "제목", "내용", imageUrls
        );

        Post post = Post.builder()
                .topic(Topic.HEALTH)
                .animalType(AnimalType.AMPHIBIAN)
                .title("제목")
                .content("내용")
                .imageNum(1)
                .build();

        given(postRepository.save(any(Post.class))).willReturn(post);

        // when
        CreatePostResDto result = postService.createPost(dto);

        // then
        verify(postImageRepository, times(0)).save(any(PostImage.class)); // 0번 호출되어야 정상
        assertThat(result.getImageUrls().size()).isEqualTo(0);
    }

    /*
     * 제목·본문 공백 검증은 서비스(EMPTY_TITLE_OR_CONTENT)에서 컨트롤러의 @Valid + DTO의 @NotBlank로
     * 옮겨졌다. 서비스를 직접 호출하는 단위 테스트로는 검증할 수 없으므로 DTO 제약을 직접 검증한다.
     */
    @Test
    @DisplayName("제목 또는 본문이 비었을 때 DTO 검증에서 거부된다")
    void createPostReqDtoRejectsBlankTitleOrContent() {
        try (ValidatorFactory factory = Validation.buildDefaultValidatorFactory()) {
            Validator validator = factory.getValidator();

            Set<ConstraintViolation<CreatePostReqDto>> blankTitle = validator.validate(
                    new CreatePostReqDto(AnimalType.AMPHIBIAN, Topic.DAILY, "", "본문 내용", List.of()));
            Set<ConstraintViolation<CreatePostReqDto>> blankContent = validator.validate(
                    new CreatePostReqDto(AnimalType.AMPHIBIAN, Topic.DAILY, "제목", " ", List.of()));

            assertThat(blankTitle).extracting(v -> v.getPropertyPath().toString()).containsExactly("title");
            assertThat(blankContent).extracting(v -> v.getPropertyPath().toString()).containsExactly("content");
        }
    }

    @Test
    @DisplayName("이미지 개수가 10개를 초과할 때 예외 발생 및 ErrorCode 검증")
    void createPostWhenImageCountExceedsLimit() {
        // given
        List<String> imageUrls = new ArrayList<>();
        for (int i = 0; i < 11; i++) {
            imageUrls.add("https://cdn.example.com/img" + i + ".jpg");
        }

        CreatePostReqDto dto = new CreatePostReqDto(
                AnimalType.AMPHIBIAN, Topic.DAILY, "제목", "본문 내용", imageUrls
        );

        // when
        CustomException ex = assertThrows(CustomException.class,
                () -> postService.createPost(dto));

        // then
        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.EXCEEDED_MAX_IMAGE_COUNT);
    }

    /*
     * 게시판 ID 존재 여부 확인은 createPost에서 사라졌고, 잘못된 카테고리 판정은 Topic.fromString이 맡는다.
     * 같은 의도(잘못된 카테고리 → INVALID_BOARD_OR_CATEGORY)를 그 위치에서 검증한다.
     */
    @Test
    @DisplayName("잘못되었거나 비어 있는 카테고리일 때 예외 발생 및 ErrorCode 검증")
    void topicFromStringWhenInvalidCategory() {
        CustomException invalid = assertThrows(CustomException.class, () -> Topic.fromString("NOT_A_TOPIC"));
        CustomException empty = assertThrows(CustomException.class, () -> Topic.fromString(""));

        assertThat(invalid.getErrorCode()).isEqualTo(ErrorCode.INVALID_BOARD_OR_CATEGORY);
        assertThat(empty.getErrorCode()).isEqualTo(ErrorCode.INVALID_BOARD_OR_CATEGORY);
    }

}
