package com.example.Petbulance_BE.domain.hospital.service;

import com.example.Petbulance_BE.domain.dashboard.service.DashboardMetricRedisService;
import com.example.Petbulance_BE.domain.hospital.dto.HospitalSearchDto;
import com.example.Petbulance_BE.domain.hospital.dto.req.HospitalSearchReqDto;
import com.example.Petbulance_BE.domain.hospital.dto.res.HospitalSearchResDto;
import com.example.Petbulance_BE.domain.hospital.dto.res.HospitalsResDto;
import com.example.Petbulance_BE.domain.hospital.repository.HospitalJpaRepository;
import com.example.Petbulance_BE.domain.hospital.repository.TagJpaRepository;
import com.example.Petbulance_BE.global.config.clock.ClockConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.TimeZone;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 병원 서비스가 "지금"을 주입된 {@link Clock}에서만 읽는지 확인한다.
 * 실제 시각과 JVM 기본 타임존에 결과가 흔들리지 않아야 한다.
 */
@ExtendWith(MockitoExtension.class)
class HospitalServiceClockTest {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    @Mock
    private HospitalJpaRepository hospitalRepository;
    @Mock
    private DashboardMetricRedisService dashboardMetricRedisService;
    @Mock
    private TagJpaRepository tagJpaRepository;

    private TimeZone originalDefaultZone;

    @BeforeEach
    void rememberDefaultZone() {
        originalDefaultZone = TimeZone.getDefault();
    }

    @AfterEach
    void restoreDefaultZone() {
        TimeZone.setDefault(originalDefaultZone);
    }

    private HospitalService serviceAt(Instant instant) {
        Clock fixed = Clock.fixed(instant, KST);
        return new HospitalService(hospitalRepository, dashboardMetricRedisService, tagJpaRepository, fixed);
    }

    /** 월 09:00~18:00, 화 10:00~19:00에만 여는 병원. 나머지 요일은 휴무. 요일마다 시간이 달라야 어느 요일을 봤는지 구분된다. */
    private HospitalSearchDto hospitalOpenMondayAndTuesday() {
        return HospitalSearchDto.builder()
                .id(1L)
                .name("테스트동물병원")
                .monIsOpen(true).monOpenTime(LocalTime.of(9, 0)).monCloseTime(LocalTime.of(18, 0))
                .tueIsOpen(true).tueOpenTime(LocalTime.of(10, 0)).tueCloseTime(LocalTime.of(19, 0))
                .wedIsOpen(false).thuIsOpen(false).friIsOpen(false).satIsOpen(false).sunIsOpen(false)
                .build();
    }

    private HospitalsResDto searchOne(HospitalService service) {
        when(hospitalRepository.searchHospitals(any())).thenReturn(List.of(hospitalOpenMondayAndTuesday()));
        HospitalSearchResDto result = service.searchHospitalsProcess(new HospitalSearchReqDto());
        assertThat(result.getList()).hasSize(1);
        return result.getList().get(0);
    }

    @Test
    @DisplayName("서비스 시계는 한국 시간대다")
    void serviceClockUsesSeoulZone() {
        assertThat(new ClockConfig().clock().getZone()).isEqualTo(KST);
    }

    @Test
    @DisplayName("월요일 14:00(KST)에는 월요일 영업시간 안이라 영업 중이다")
    void openDuringBusinessHours() {
        Instant mondayAfternoon = Instant.parse("2026-12-14T05:00:00Z"); // 월 14:00 KST

        HospitalsResDto hospital = searchOne(serviceAt(mondayAfternoon));

        assertThat(hospital.getIsOpenNow()).isTrue();
        assertThat(hospital.getOpenHours()).isEqualTo("09:00 ~ 18:00");
    }

    @Test
    @DisplayName("월요일 23:00(KST)에는 영업이 끝나 닫혀 있고 다음 영업일 시간을 보여준다")
    void closedAfterBusinessHours() {
        Instant mondayNight = Instant.parse("2026-12-14T14:00:00Z"); // 월 23:00 KST

        HospitalsResDto hospital = searchOne(serviceAt(mondayNight));

        assertThat(hospital.getIsOpenNow()).isFalse();
        assertThat(hospital.getOpenHours()).isEqualTo("10:00 ~ 19:00"); // 다음 영업일인 화요일 시간
    }

    @Test
    @DisplayName("JVM 기본 타임존이 UTC여도 한국 기준 요일·시각으로 판단한다")
    void ignoresJvmDefaultTimeZone() {
        // UTC로는 일요일 16:30, 한국 시간으로는 월요일 01:30인 순간
        Instant instant = Instant.parse("2026-12-13T16:30:00Z");
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));

        HospitalService service = serviceAt(instant);
        service.hospitalMatching("응급", null, 37.5, 127.0);

        ArgumentCaptor<DayOfWeek> day = ArgumentCaptor.forClass(DayOfWeek.class);
        ArgumentCaptor<LocalTime> time = ArgumentCaptor.forClass(LocalTime.class);
        verify(hospitalRepository).findMatchingHospitals(isNull(), any(), any(), any(), day.capture(), time.capture());

        assertThat(day.getValue()).isEqualTo(DayOfWeek.MONDAY);
        assertThat(time.getValue()).isEqualTo(LocalTime.of(1, 30));
    }

    @Test
    @DisplayName("JVM 기본 타임존이 로스앤젤레스여도 영업 중 판정이 같다")
    void sameOpenResultUnderDifferentJvmZone() {
        Instant mondayAfternoon = Instant.parse("2026-12-14T05:00:00Z"); // 월 14:00 KST
        TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"));

        HospitalsResDto hospital = searchOne(serviceAt(mondayAfternoon));

        assertThat(hospital.getIsOpenNow()).isTrue();
    }
}
