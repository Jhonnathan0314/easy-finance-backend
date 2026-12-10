package com.easyfinance.notes.entrypoint.rest;

import com.easyfinance.notes.application.port.in.GetPersonalNotePort;
import com.easyfinance.notes.application.port.in.SavePersonalNotePort;
import com.easyfinance.notes.application.response.PersonalNoteResponse;
import com.easyfinance.notes.entrypoint.rest.dto.PersonalNoteRequest;
import com.easyfinance.notes.entrypoint.rest.dto.PersonalNoteResponseDto;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/personal-note")
public class PersonalNoteController {

    private final GetPersonalNotePort getPersonalNotePort;
    private final SavePersonalNotePort savePersonalNotePort;

    public PersonalNoteController(GetPersonalNotePort getPersonalNotePort, SavePersonalNotePort savePersonalNotePort) {
        this.getPersonalNotePort = getPersonalNotePort;
        this.savePersonalNotePort = savePersonalNotePort;
    }

    @GetMapping
    public PersonalNoteResponseDto get() {
        return toDto(getPersonalNotePort.getPersonalNote());
    }

    @PutMapping
    public PersonalNoteResponseDto save(@Valid @RequestBody PersonalNoteRequest request) {
        return toDto(savePersonalNotePort.savePersonalNote(request.content()));
    }

    private static PersonalNoteResponseDto toDto(PersonalNoteResponse response) {
        return new PersonalNoteResponseDto(response.content(), response.updatedAt());
    }
}
