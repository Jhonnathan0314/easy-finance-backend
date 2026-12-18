package com.easyfinance.exports.report;

import java.util.List;

/** Hoja alimentada por una consulta SQL de solo lectura. El orden de las columnas del SELECT debe coincidir con {@code cols}. */
record SqlSheet(String name, List<Col> cols, String sql) {
}
