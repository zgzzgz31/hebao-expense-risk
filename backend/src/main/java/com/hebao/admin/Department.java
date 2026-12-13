package com.hebao.admin;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "department")
public class Department {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 64)
    private String name;

    public static Department create(String name) {
        Department dept = new Department();
        dept.name = name;
        return dept;
    }

    public Long getId() {
        return id;
    }

    public String getName() {
        return name;
    }
}
