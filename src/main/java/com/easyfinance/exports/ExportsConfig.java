package com.easyfinance.exports;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties({ExportsProperties.class, BackupProperties.class})
public class ExportsConfig {
}
