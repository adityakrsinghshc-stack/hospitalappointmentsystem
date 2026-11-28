package com.hospital.appointments;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
class AccountInvitationController {
    private final AccountInvitationService invitations;

    AccountInvitationController(AccountInvitationService invitations) {
        this.invitations = invitations;
    }

    record ReceptionistInput(@NotBlank @Email @Size(max = 254) String email,
                             @NotBlank @Size(max = 120) String name) {}

    record Activation(@NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{43}") String token,
                      @NotBlank @Size(min = 12, max = 72) String password) {}

    @PostMapping("/patients/{id}/invitation")
    @PreAuthorize("hasAnyRole('ADMIN','RECEPTIONIST')")
    ResponseEntity<AccountInvitationService.Invitation> invitePatient(@PathVariable long id) {
        return created(invitations.invitePatient(id));
    }

    @PostMapping("/doctors/{id}/invitation")
    @PreAuthorize("hasRole('ADMIN')")
    ResponseEntity<AccountInvitationService.Invitation> inviteDoctor(@PathVariable long id) {
        return created(invitations.inviteDoctor(id));
    }

    @PostMapping("/staff/invitation")
    @PreAuthorize("hasRole('ADMIN')")
    ResponseEntity<AccountInvitationService.Invitation> inviteReceptionist(@Valid @RequestBody ReceptionistInput input) {
        return created(invitations.inviteReceptionist(input.email(), input.name()));
    }

    @PostMapping("/auth/activate")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void activate(@Valid @RequestBody Activation input) {
        invitations.activate(input.token(), input.password());
    }

    private static ResponseEntity<AccountInvitationService.Invitation> created(AccountInvitationService.Invitation invitation) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(invitation);
    }
}
