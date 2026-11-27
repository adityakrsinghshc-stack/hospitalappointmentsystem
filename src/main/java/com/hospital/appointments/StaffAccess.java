package com.hospital.appointments;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

@Component
class StaffAccess {
    record Actor(String username, String role, Long doctorId, Long patientId) {
        Actor(String username, String role, Long doctorId) {
            this(username, role, doctorId, null);
        }
    }

    static Actor current() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof Actor actor) {
            return actor;
        }
        throw ApiProblem.forbidden("An authenticated account is required.");
    }
}
