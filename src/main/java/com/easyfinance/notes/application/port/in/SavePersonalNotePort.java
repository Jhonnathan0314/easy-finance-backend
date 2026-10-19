package com.easyfinance.notes.application.port.in;

import com.easyfinance.notes.application.response.PersonalNoteResponse;

public interface SavePersonalNotePort {

    PersonalNoteResponse savePersonalNote(String content);
}
