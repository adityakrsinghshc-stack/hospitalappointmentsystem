package com.hospital.appointments;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/profile")
class ProfileController {
    private final ProfileService profiles;

    ProfileController(ProfileService profiles) {
        this.profiles = profiles;
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('ADMIN','RECEPTIONIST','DOCTOR','PATIENT')")
    ProfileService.ProfileView profile() {
        return profiles.profile();
    }

    @PostMapping("/visits/{id}/{decision}")
    @PreAuthorize("hasRole('PATIENT')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void respond(@org.springframework.web.bind.annotation.PathVariable long id,
                 @org.springframework.web.bind.annotation.PathVariable String decision) {
        profiles.respond(id, decision);
    }

    record Personal(@NotNull @jakarta.validation.constraints.Size(max=40) String gender,
                    @NotNull @jakarta.validation.constraints.Pattern(regexp="((A|B|AB|O)[+-])?") String bloodGroup,
                    @NotNull @jakarta.validation.constraints.Size(max=300) String address) {}

    @PostMapping("/personal")
    @PreAuthorize("hasRole('PATIENT')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void personal(@Valid @RequestBody Personal input) { profiles.updatePersonal(input); }

    @GetMapping("/schedule")
    @PreAuthorize("hasRole('DOCTOR')")
    ProfileService.DoctorSchedule schedule(
            @RequestParam(name = "date", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return profiles.schedule(date);
    }

    @GetMapping("/staff")
    @PreAuthorize("hasRole('ADMIN')")
    List<ProfileService.StaffView> staff() {
        return profiles.staff();
    }

    @PostMapping("/shifts")
    @PreAuthorize("hasRole('ADMIN')")
    @ResponseStatus(HttpStatus.CREATED)
    ProfileService.ShiftView assignShift(@Valid @RequestBody ShiftInput input) {
        return profiles.assignShift(input.staffId(), input.startsAt(), input.endsAt());
    }

    record ShiftInput(@NotNull @Positive Long staffId, @NotNull LocalDateTime startsAt, @NotNull LocalDateTime endsAt) {}
}
