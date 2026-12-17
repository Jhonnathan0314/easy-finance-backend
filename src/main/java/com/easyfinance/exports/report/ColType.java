package com.easyfinance.exports.report;

/** Tipo de columna: define el estilo (formato) y cómo se lee el valor. Los {@code null} siempre salen como celda vacía, nunca como 0. */
enum ColType {
    TEXT, DATE, MONEY, PERCENT, INT, ENUM
}
