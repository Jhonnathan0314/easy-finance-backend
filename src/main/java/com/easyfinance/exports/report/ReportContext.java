package com.easyfinance.exports.report;

import java.time.LocalDate;

/**
 * Parámetros temporales del informe. {@code from}/{@code to} filtran SOLO los movimientos del período; {@code cutoff} es la fecha de corte de los saldos
 * (= {@code to}, o hoy si no hay, nunca posterior a hoy); los compromisos futuros se leen desde {@code cutoff} hacia adelante.
 */
record ReportContext(long accountId, LocalDate from, LocalDate to, LocalDate cutoff, LocalDate today) {
}
