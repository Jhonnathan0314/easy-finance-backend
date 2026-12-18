package com.easyfinance.imports.application;

import com.easyfinance.accounts.application.service.AccountAccess;
import com.easyfinance.shared.application.CurrentUser;

public record ImportContext(Long accountId, AccountAccess access, CurrentUser user) {
}
