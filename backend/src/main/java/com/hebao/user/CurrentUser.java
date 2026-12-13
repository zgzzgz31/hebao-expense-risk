package com.hebao.user;

import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

@Component
public class CurrentUser {

    private static final String REQUEST_ATTR_PREFIX = "hebao.currentUser:";

    private final AppUserRepository appUserRepository;

    public CurrentUser(AppUserRepository appUserRepository) {
        this.appUserRepository = appUserRepository;
    }

    public AppUser require() {
        String username = SecurityContextHolder.getContext().getAuthentication().getName();
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (attrs != null) {
            String key = REQUEST_ATTR_PREFIX + username;
            Object cached = attrs.getAttribute(key, RequestAttributes.SCOPE_REQUEST);
            if (cached instanceof AppUser cachedUser) {
                return cachedUser;
            }
            AppUser loaded = appUserRepository.findByUsername(username).orElseThrow();
            attrs.setAttribute(key, loaded, RequestAttributes.SCOPE_REQUEST);
            return loaded;
        }
        return appUserRepository.findByUsername(username).orElseThrow();
    }

    public static boolean canSubmit(AppUser user) {
        if (user.getRole() == Role.EMPLOYEE) {
            return true;
        }
        return user.getRole() == Role.MANAGER && user.getManagerId() != null;
    }
}
