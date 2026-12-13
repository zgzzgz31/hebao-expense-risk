package com.hebao.user;

import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

@Component
public class CurrentUser {

    private final AppUserRepository appUserRepository;

    public CurrentUser(AppUserRepository appUserRepository) {
        this.appUserRepository = appUserRepository;
    }

    public AppUser require() {
        String username = SecurityContextHolder.getContext().getAuthentication().getName();
        return appUserRepository.findByUsername(username).orElseThrow();
    }

    public static boolean canSubmit(AppUser user) {
        if (user.getRole() == Role.EMPLOYEE) {
            return true;
        }
        return user.getRole() == Role.MANAGER && user.getManagerId() != null;
    }
}
