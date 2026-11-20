package com.myhome.expense;

import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.annotations.Delete;

/**
 * 생활비 조회·등록·수정·삭제에 필요한 SQL을 실행한다.
 * 사용자별 데이터를 구분하도록 조회와 변경 조건에 사용자 ID를 포함한다.
 */
@Mapper
public interface ExpenseMapper {

    /**
     * 로그인한 사용자의 생활비 중 검색 조건에 맞는 전체 건수를 조회한다.
     * 페이지 수가 목록과 일치하도록 findPage와 동일한 검색 조건을 사용한다.
     * COUNT_BIG 결과를 받을 수 있도록 반환형은 long을 사용한다.
     */
    @Select("""
        <script>
        SELECT COUNT_BIG(*)
        FROM dbo.EXPENSE e
        INNER JOIN dbo.EXPENSE_CATEGORY c
            ON c.ID = e.CATEGORY_ID
        WHERE e.USER_ID = #{userId}
         <if test="searchTitle != null and searchTitle != ''">
            AND e.TITLE LIKE CONCAT('%', #{searchTitle}, '%')
         </if>
         <if test="categoryId != null">
            AND e.CATEGORY_ID = #{categoryId}
         </if>
         <if test="searchType != null and searchType != ''">
            AND e.EXPENSE_TYPE = #{searchType}
         </if>
        </script>
    """)
    long countAll(
            @Param("userId") Long userId,
            @Param("searchTitle") String searchTitle,
            @Param("categoryId") Long categoryId,
            @Param("searchType") String searchType
    );

    /**
     * 검색 조건에 맞는 생활비를 페이지 단위로 조회한다.
     * 카테고리 테이블을 연결하여 화면에 표시할 카테고리명도 가져온다.
     * 지출일이 최신인 항목부터 조회하고, 같은 날짜는 ID 내림차순으로 정렬한다.
     * offset만큼 건너뛴 뒤 size개까지 가져온다.
     */
    @Select("""
        <script>
        SELECT
            e.ID AS id,
            e.CATEGORY_ID AS categoryId,
            c.NAME AS categoryName,
            e.AMOUNT AS amount,
            e.EXPENSE_DATE AS expenseDate,
            e.EXPENSE_TYPE AS expenseType,
            e.PAYMENT_METHOD AS paymentMethod,
            e.TITLE AS title,
            e.MEMO AS memo
        FROM dbo.EXPENSE e
        INNER JOIN dbo.EXPENSE_CATEGORY c
            ON c.ID = e.CATEGORY_ID
        WHERE e.USER_ID = #{userId}
         <if test="searchTitle != null and searchTitle != ''">
            AND e.TITLE LIKE CONCAT('%', #{searchTitle}, '%')
         </if>
         <if test="categoryId != null">
            AND e.CATEGORY_ID = #{categoryId}
         </if>
         <if test="searchType != null and searchType != ''">
            AND e.EXPENSE_TYPE = #{searchType}
         </if>
        ORDER BY e.EXPENSE_DATE DESC, e.ID DESC
        OFFSET #{offset} ROWS
        FETCH NEXT #{size} ROWS ONLY
        </script>
    """)
    List<ExpenseResponse> findPage(
            @Param("userId") Long userId,
            @Param("searchTitle") String searchTitle,
            @Param("categoryId") Long categoryId,
            @Param("searchType") String searchType,
            @Param("offset") long offset,
            @Param("size") int size
    );

    /**
     * 등록 요청의 카테고리가 실제로 존재하는지 확인한다.
     */
    @Select("""
        SELECT COUNT(*)
        FROM dbo.EXPENSE_CATEGORY
        WHERE ID = #{categoryId}
        """)
    int countById(@Param("categoryId") Long categoryId);

    /**
     * 지출을 등록하고 저장된 행 수를 반환한다.
     * 생성·수정 일시는 DB의 기본값을 사용한다.
     */
    @Insert("""
        INSERT INTO dbo.EXPENSE (
            USER_ID,
            CATEGORY_ID,
            AMOUNT,
            EXPENSE_DATE,
            EXPENSE_TYPE,
            PAYMENT_METHOD,
            TITLE,
            MEMO
        )
        VALUES (
            #{userId},
            #{request.categoryId},
            #{request.amount},
            #{request.expenseDate},
            #{request.expenseType},
            #{request.paymentMethod},
            #{request.title},
            #{request.memo}
        )
        """)
    int insert(@Param("userId") Long userId, @Param("request") ExpenseCreateRequest request);

    /**
     * 해당 사용자의 지출만 수정한다.
     * 생성 일시는 유지하고 수정 일시만 갱신한다.
     */
    @Update("""
        UPDATE dbo.EXPENSE
        SET CATEGORY_ID = #{request.categoryId},
            AMOUNT = #{request.amount},
            EXPENSE_DATE = #{request.expenseDate},
            EXPENSE_TYPE = #{request.expenseType},
            PAYMENT_METHOD = #{request.paymentMethod},
            TITLE = #{request.title},
            MEMO = #{request.memo},
            UPDATED_DT = SYSUTCDATETIME()
        WHERE ID = #{id}
          AND USER_ID = #{userId}
        """)
    int update(@Param("id") Long id, @Param("userId") Long userId, @Param("request") ExpenseUpdateRequest request);

    // 해당 사용자의 지출만 삭제하고, 삭제된 행 수를 반환한다.
    @Delete("""
        DELETE FROM dbo.EXPENSE
        WHERE ID = #{id}
          AND USER_ID = #{userId}
        """)
    int deleteByIdAndUserId(@Param("id") Long id, @Param("userId") Long userId);

    /**
     * 생활비가 해당 사용자의 고정 지출 납부 기록에 연결되어 있는지 확인한다.
     * 연결된 기록이 있으면 true를 반환하여 서비스에서 직접 수정·삭제를 차단한다.
     */
    @Select("""
    SELECT CAST(
        CASE WHEN EXISTS (
            SELECT 1
            FROM dbo.RECURRING_PAYMENT
            WHERE USER_ID = #{userId}
              AND EXPENSE_ID = #{expenseId}
        ) THEN 1 ELSE 0 END
        AS BIT
    )
    """)
    boolean existsRecurringPayment(
            @Param("userId") Long userId,
            @Param("expenseId") Long expenseId
    );


    /**
     * 로그인한 사용자의 선택 월 지출을 조회한다.
     * 월 시작일 이상, 다음 달 시작일 미만의 범위로 검색한다.
     * 같은 날짜의 항목은 ID 내림차순으로 정렬한다.
     */
    @Select("""
    SELECT
        e.ID AS id,
        e.CATEGORY_ID AS categoryId,
        c.NAME AS categoryName,
        e.AMOUNT AS amount,
        e.EXPENSE_DATE AS expenseDate,
        e.EXPENSE_TYPE AS expenseType,
        e.PAYMENT_METHOD AS paymentMethod,
        e.TITLE AS title,
        e.MEMO AS memo
    FROM dbo.EXPENSE e
    INNER JOIN dbo.EXPENSE_CATEGORY c
        ON c.ID = e.CATEGORY_ID
    WHERE e.USER_ID = #{userId}
      AND e.EXPENSE_DATE >= #{monthStart,jdbcType=DATE}
      AND e.EXPENSE_DATE < #{nextMonthStart,jdbcType=DATE}
    ORDER BY e.EXPENSE_DATE DESC, e.ID DESC
    """)
    List<ExpenseResponse> findMonthly(
            @Param("userId") Long userId,
            @Param("monthStart") java.time.LocalDate monthStart,
            @Param("nextMonthStart") java.time.LocalDate nextMonthStart
    );
}

