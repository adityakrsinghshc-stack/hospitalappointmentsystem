package com.hospital.appointments;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

@Component
class StaffAccess {
    record Actor(String username, String role, Long doctorId) {}

    static Actor current() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof Actor actor) {
            return actor;
        }
        throw ApiProblem.forbidden("Staff access is required.");
    }
}
