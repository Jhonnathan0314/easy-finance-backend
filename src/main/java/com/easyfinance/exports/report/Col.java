package com.easyfinance.exports.report;

/** Definición de una columna del informe. */
record Col(String header, ColType type, int width) {
    static Col text(String h, int w) { return new Col(h, ColType.TEXT, w); }
    static Col date(String h) { return new Col(h, ColType.DATE, 13); }
    static Col money(String h) { return new Col(h, ColType.MONEY, 18); }
    static Col pct(String h) { return new Col(h, ColType.PERCENT, 12); }
    static Col num(String h) { return new Col(h, ColType.INT, 10); }
    static Col en(String h, int w) { return new Col(h, ColType.ENUM, w); }
    static Col en(String h) { return new Col(h, ColType.ENUM, 20); }
}
