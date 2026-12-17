package com.easyfinance.imports.application.port.out;

import com.easyfinance.imports.application.template.TemplateSpec;

public interface ImportTemplateWriterPort {

    byte[] write(TemplateSpec spec);
}
