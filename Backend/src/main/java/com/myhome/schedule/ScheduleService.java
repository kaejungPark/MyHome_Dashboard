package com.myhome.schedule;

import com.myhome.common.response.PageResponse;
import com.myhome.common.validation.DateValidator;
import com.myhome.common.validation.MonthValidator;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import com.myhome.common.validation.PageValidator;
import com.myhome.common.util.PageUtils;
import java.time.LocalDate;
import java.util.List;
import java.time.temporal.ChronoUnit;

@Service
public class ScheduleService {

    private final ScheduleMapper scheduleMapper;
    private static final String DATE_RANGE_MESSAGE = "마감일은 시작일보다 빠를 수 없습니다.";

    public ScheduleService(ScheduleMapper scheduleMapper) {
        this.scheduleMapper = scheduleMapper;
    }

    /**
     * 로그인한 사용자의 일정 중 조회 월과 기간이 겹치는 일정을 조회한다.
     * 같은 조건으로 전체 건수를 구한 뒤, 요청한 페이지의 일정과 페이지 정보를 함께 반환한다.
     */
    @Transactional(readOnly = true)
    public PageResponse<ScheduleResponse> getSchedul(
            Long userId,
            String month,
            int page,
            int size
    ) {
        // 페이지 번호와 페이지 크기를 검증한다.
        PageValidator.validate(page, size);

        // 화면에서 받은 '2026-11'을 11월 1일로 바꾼다. Mapper는 이 날짜로 조회 월의 첫날과 마지막 날을 정한다.
        LocalDate monthValid = MonthValidator.parseMonth(month).atDay(1);

        // 곱하기 전에 long으로 변환하여 정수 범위 초과를 방지한다.
        long offset = PageUtils.calculateOffset(page, size);

        // 목록과 동일한 조건으로 전체 일정 수를 조회한다.
        long totalCount = scheduleMapper.countAll(userId, monthValid);

        // 나머지가 있으면 마지막 페이지를 하나 추가한다.
        long totalPages = PageUtils.calculateTotalPages(totalCount, size);

        // 조회 결과가 없거나 요청한 페이지가 범위를 넘으면 빈 목록을 반환한다.
        List<ScheduleResponse> items = offset >= totalCount
                ? List.of()
                : scheduleMapper.findPage(userId, monthValid, offset, size);

        return new PageResponse<>(
                items,
                page,
                size,
                totalCount,
                totalPages
        );

    }

    /**
     * 시작일과 마감일을 확인한 뒤 로그인한 사용자의 일정으로 등록한다.
     * 시작일과 마감일이 같은 하루짜리 일정도 등록할 수 있다.
     */
    @Transactional
    public void createSchedule(Long userId, ScheduleSaveRequest request) {

        // 저장 전에 시작일과 마감일의 순서를 검증한다.
        DateValidator.validateDateRange(request.startDate(), request.dueDate(), DATE_RANGE_MESSAGE);

        int insertRow = scheduleMapper.insert(userId, request);

        // 정상 등록은 1행이다. 다른 결과이면 예외를 발생시켜 롤백한다.
        if (insertRow != 1) {
            throw new IllegalStateException("등록 중 오류가 발생했습니다.");
        }

    }

    /**
     * 일정 ID와 날짜 범위를 확인한 뒤 로그인한 사용자의 일정을 수정한다.
     * 제목, 기간, 완료 여부 등은 화면에서 전달한 값으로 갱신한다.
     */
    @Transactional
    public void updateSchedule(Long userId, Long id, ScheduleSaveRequest request) {

        if (id <= 0) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "수정 중 오류가 발생하였습니다."
            );
        }

        // 저장 전에 시작일과 마감일의 순서를 검증한다.
        DateValidator.validateDateRange(request.startDate(), request.dueDate(), DATE_RANGE_MESSAGE);

        int updateRow =  scheduleMapper.update(id, userId, request);

        // 일정 ID와 사용자 ID가 모두 일치하는 행이 없으면 수정 대상을 찾을 수 없으므로 404를 반환한다.
        if (updateRow == 0) {
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND, "일정 수정중 오류가 발생하였습니다."
            );
        }

        // 일정 하나를 수정하는 요청이므로 정확히 1행이 수정됐는지 확인한다.
        if (updateRow != 1) {
            throw new IllegalStateException("일정 수정중 오류가 발생하였습니다.");
        }
    }


    /**
     * 일정을 삭제한다.
     * 대상이 없거나 다른 사용자 소유이면 404를 반환한다.
     */
    @Transactional
    public void deleteSchedule(Long userId, Long id) {
        if (id <= 0) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "삭제 중 오류가 발생하였습니다."
            );
        }

        int deletedRows = scheduleMapper.delete(id, userId);

        if (deletedRows == 0) {
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND, "일정 삭제 중 오류가 발생하였습니다."
            );
        }

        if (deletedRows != 1) {
            throw new IllegalStateException("일정 삭제 중 오류가 발생하였습니다.");
        }
    }

    /**
     * 매주 또는 매월 반복되는 일정을 종료일까지 생성한다.
     * 각 회차는 독립된 일정으로 저장해 개별 수정·삭제가 가능하다.
     * 한 건이라도 등록에 실패하면 전체 작업을 롤백한다.
     */
    @Transactional
    public void createRepeatedSchedules(
            Long userId,
            ScheduleSaveRequest request,
            String repeatType,
            String repeatUntil
    ) {
        // 기존 일정과 동일하게 시작일과 마감일 순서를 검증한다.
        DateValidator.validateDateRange(
                request.startDate(),
                request.dueDate(),
                DATE_RANGE_MESSAGE
        );

        // 매주와 매월만 반복 등록 대상으로 허용한다.
        if (!"WEEKLY".equals(repeatType)
                && !"MONTHLY".equals(repeatType)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "반복 주기를 확인해 주세요."
            );
        }

        // 종료일의 형식과 실제 존재하는 날짜인지 검증한다.
        LocalDate endDate =
                DateValidator.parseOptionalDate(repeatUntil);

        if (endDate == null || endDate.isBefore(request.startDate())) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "반복 종료일은 시작일보다 빠를 수 없습니다."
            );
        }

        // 반복 일정은 각 회차를 미완료 상태로 등록한다.
        if (Boolean.TRUE.equals(request.completed())) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "반복 일정은 미완료 상태로 등록해 주세요."
            );
        }

        // 여러 날에 걸친 일정은 기존 일정의 기간을 유지한다.
        long duration = ChronoUnit.DAYS.between(
                request.startDate(),
                request.dueDate()
        );

        // 과도한 반복 등록을 방지한다.
        final int maxCount = 100;

        for (int index = 0; ; index++) {

            // 최초 시작일을 기준으로 계산해 월말 날짜가 계속 밀리지 않도록 한다.
            LocalDate nextStart = "WEEKLY".equals(repeatType)
                    ? request.startDate().plusWeeks(index)
                    : request.startDate().plusMonths(index);

            // 반복 종료일 당일까지 시작하는 회차를 포함한다.
            if (nextStart.isAfter(endDate)) {
                break;
            }

            // 제한을 초과하면 앞에서 등록한 일정도 함께 롤백한다.
            if (index >= maxCount) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "반복 일정은 최대 100건까지 등록할 수 있습니다."
                );
            }

            // 최초 일정과 동일한 기간을 적용해 회차별 마감일을 계산한다.
            LocalDate nextDue = nextStart.plusDays(duration);

            if (nextDue.getYear() > 9999) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "반복 일정의 날짜 범위를 확인해 주세요."
                );
            }

            // 제목·유형·금액·메모는 유지하고 날짜만 변경한다.
            ScheduleSaveRequest repeatedRequest =
                    new ScheduleSaveRequest(
                            request.title(),
                            request.scheduleType(),
                            nextStart,
                            nextDue,
                            false,
                            request.amount(),
                            request.memo()
                    );

            // 기존 Mapper를 재사용해 일정 한 건을 등록한다.
            int insertRow = scheduleMapper.insert(
                    userId,
                    repeatedRequest
            );

            if (insertRow != 1) {
                throw new IllegalStateException(
                        "반복 일정 등록 중 오류가 발생했습니다."
                );
            }
        }
    }
}
