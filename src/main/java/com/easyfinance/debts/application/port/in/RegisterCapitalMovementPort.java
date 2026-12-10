package com.easyfinance.debts.application.port.in;

import com.easyfinance.debts.application.command.RegisterCapitalMovementCommand;
import com.easyfinance.debts.application.response.RegisterCapitalMovementResponse;

public interface RegisterCapitalMovementPort {

    RegisterCapitalMovementResponse registerCapitalMovement(RegisterCapitalMovementCommand command);
}
