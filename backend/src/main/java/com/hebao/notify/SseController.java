package com.hebao.notify;

import com.hebao.auth.JwtService;
import com.hebao.common.ApiResponse;
import com.hebao.user.AppUser;
import com.hebao.user.CurrentUser;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/events")
public class SseController {

    private final CurrentUser currentUser;
    private final SseNotificationHub hub;
    private final JwtService jwtService;

    public SseController(CurrentUser currentUser, SseNotificationHub hub, JwtService jwtService) {
        this.currentUser = currentUser;
        this.hub = hub;
        this.jwtService = jwtService;
    }

    @PostMapping("/ticket")
    public ApiResponse<SseTicketView> issueTicket() {
        AppUser user = currentUser.require();
        return ApiResponse.ok(new SseTicketView(jwtService.issueSseTicket(user), 30));
    }

    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream() {
        AppUser user = currentUser.require();
        return hub.connect(user.getId());
    }

    public record SseTicketView(String ticket, int expiresInSeconds) {
    }
}
