package pe.uni.so.comparador;

import java.io.IOException;
import java.io.Writer;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.DecimalFormatSymbols;
import java.util.ArrayList;
import java.util.List;
import pe.uni.so.excepciones.ParametroInvalidoException;

/**
 * Exporta la comparación a CSV: UTF-8 con BOM, separador «;» y separador decimal de la configuración
 * regional.
 * El archivo comienza con un bloque de parámetros y continúa con una fila por corrida.
 * Requisito: G1.
 */
public final class ExportadorCsv {

    public static final char SEPARADOR = ';';
    private static final String BOM = "﻿";

    /** Parámetros que encabezan el archivo. */
    public record Parametros(String maquina, String carga, long semilla, int procesos) {}

    private final char decimal;

    /** Usa el separador decimal de la configuración regional. */
    public ExportadorCsv() { this(DecimalFormatSymbols.getInstance().getDecimalSeparator()); }

    public ExportadorCsv(char decimal) {
        if (decimal == SEPARADOR || decimal == '"' || Character.isLetterOrDigit(decimal) || Character.isWhitespace(decimal))
            throw new ParametroInvalidoException("Separador decimal inválido para el CSV: «" + decimal + "»");
        this.decimal = decimal;
    }

    /** Contenido del CSV, sin BOM. */
    public String texto(Parametros p, List<Resultado> resultados) {
        if (p == null) throw new ParametroInvalidoException("Faltan los parámetros de la comparación");
        if (resultados == null || resultados.isEmpty()) throw new ParametroInvalidoException("No hay resultados para exportar");
        StringBuilder sb = new StringBuilder();
        linea(sb, List.of("Comparación de configuraciones — simulador de SO (SW407)"));
        linea(sb, List.of("Máquina", p.maquina()));
        linea(sb, List.of("Carga", p.carga()));
        linea(sb, List.of("Semilla", Long.toString(p.semilla())));
        linea(sb, List.of("Procesos", Integer.toString(p.procesos())));
        sb.append("\r\n");
        List<String> cabecera = new ArrayList<>(List.of("Serie", "Política", "Estrategia", "Procesos", "Terminados"));
        for (Columna c : Columna.values()) cabecera.add(c.etiqueta);
        cabecera.add("Mejor en");
        cabecera.add("Nota");
        linea(sb, cabecera);
        for (Resultado r : resultados) {
            List<String> celdas = new ArrayList<>(List.of(r.serie().etiqueta, r.politica(), r.estrategia(),
                    Integer.toString(r.procesos()), Integer.toString(r.terminados())));
            List<String> mejores = new ArrayList<>();
            for (Columna c : Columna.values()) {
                celdas.add(numero(c.valor(r), c.decimales));
                if (c.esMejor(r, resultados)) mejores.add(c.etiqueta);
            }
            celdas.add(String.join(", ", mejores));
            celdas.add(r.nota());
            linea(sb, celdas);
        }
        return sb.toString();
    }

    /**
     * Escribe el CSV con BOM mediante un archivo temporal que reemplaza al destino solo si se cerró
     * correctamente.
     */
    public void escribir(Path archivo, Parametros p, List<Resultado> resultados) throws IOException {
        String contenido = texto(p, resultados);
        Path destino = archivo.toAbsolutePath();
        Path carpeta = destino.getParent();
        if (carpeta != null) Files.createDirectories(carpeta);
        Path temporal = Files.createTempFile(carpeta, ".comparacion-", ".csv.tmp");
        try {
            try (Writer w = Files.newBufferedWriter(temporal, StandardCharsets.UTF_8)) {
                w.write(BOM);
                w.write(contenido);
            }
            try {
                Files.move(temporal, destino, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporal, destino, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporal);
        }
    }

    String numero(double v, int decimales) {
        String s = BigDecimal.valueOf(v).setScale(decimales, RoundingMode.HALF_UP).toPlainString();
        return decimal == '.' ? s : s.replace('.', decimal);
    }

    private static void linea(StringBuilder sb, List<String> celdas) {
        for (int i = 0; i < celdas.size(); i++) {
            if (i > 0) sb.append(SEPARADOR);
            sb.append(celda(celdas.get(i)));
        }
        sb.append("\r\n");
    }

    /**
     * Escapa la celda según RFC 4180 y antepone un apóstrofo a los textos que Excel interpretaría como
     * fórmula.
     */
    static String celda(String s) {
        if (s == null) return "";
        if (!s.isEmpty() && "=+-@".indexOf(s.charAt(0)) >= 0) s = "'" + s;
        if (s.indexOf(SEPARADOR) < 0 && s.indexOf('"') < 0 && s.indexOf('\n') < 0 && s.indexOf('\r') < 0) return s;
        return '"' + s.replace("\"", "\"\"") + '"';
    }
}
