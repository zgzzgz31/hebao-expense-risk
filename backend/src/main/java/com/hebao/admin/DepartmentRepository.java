package com.hebao.admin;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;

public interface DepartmentRepository extends JpaRepository<Department, Long> {

    Optional<Department> findByName(String name);

    @Query(value = "SELECT id FROM department WHERE id = :id FOR UPDATE", nativeQuery = true)
    Long lockIdForUpdate(Long id);
}
