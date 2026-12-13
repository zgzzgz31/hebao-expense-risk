package com.hebao.admin;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

public interface DepartmentBudgetRepository extends JpaRepository<DepartmentBudget, Long> {

    List<DepartmentBudget> findByBudgetMonthOrderByDepartmentIdAsc(String budgetMonth);

    Optional<DepartmentBudget> findByDepartmentIdAndBudgetMonth(Long departmentId, String budgetMonth);

    boolean existsByDepartmentIdAndBudgetMonth(Long departmentId, String budgetMonth);

    Optional<DepartmentBudget> findTopByDepartmentIdOrderByBudgetMonthDesc(Long departmentId);

    @Modifying
    @Query(value = """
            INSERT IGNORE INTO department_budget
                (department_id, budget_month, monthly_limit, frozen_amount, spent_amount, version, updated_at)
            VALUES (:departmentId, :budgetMonth, :monthlyLimit, 0.00, 0.00, 0, NOW(6))
            """, nativeQuery = true)
    int insertIgnoreMonthBudget(Long departmentId, String budgetMonth, BigDecimal monthlyLimit);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select b from DepartmentBudget b where b.departmentId = :departmentId and b.budgetMonth = :budgetMonth")
    Optional<DepartmentBudget> lockByDepartmentIdAndBudgetMonth(Long departmentId, String budgetMonth);
}
