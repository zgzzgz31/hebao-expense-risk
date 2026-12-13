package com.hebao.admin;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;

public interface DepartmentBudgetRepository extends JpaRepository<DepartmentBudget, Long> {

    List<DepartmentBudget> findByBudgetMonthOrderByDepartmentIdAsc(String budgetMonth);

    Optional<DepartmentBudget> findByDepartmentIdAndBudgetMonth(Long departmentId, String budgetMonth);

    Optional<DepartmentBudget> findTopByDepartmentIdOrderByBudgetMonthDesc(Long departmentId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select b from DepartmentBudget b where b.departmentId = :departmentId and b.budgetMonth = :budgetMonth")
    Optional<DepartmentBudget> lockByDepartmentIdAndBudgetMonth(Long departmentId, String budgetMonth);
}
