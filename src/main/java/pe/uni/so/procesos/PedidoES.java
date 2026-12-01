package pe.uni.so.procesos;

import pe.uni.so.es.Dispositivo;
import pe.uni.so.es.SolicitudES.Operacion;
import pe.uni.so.excepciones.ParametroInvalidoException;

/**
 * Pedido de E/S planificado: al completar {@code instante} instrucciones, el proceso hace la llamada al
 * sistema 0x80 a ese dispositivo.
 * Requisito: E2, E10, P11.
 * @param instante instrucciones ejecutadas al momento del pedido (ecuación 5)
 * @param dispositivo dispositivo destino (ecuación 6)
 * @param operacion lectura o escritura
 * @param duracion ticks de servicio a velocidad normal (ecuación 4)
 */
public record PedidoES(int instante, Dispositivo dispositivo, Operacion operacion, int duracion) {
    public PedidoES {
        if (instante < 1) throw new ParametroInvalidoException("Un pedido de E/S ocurre tras al menos 1 instrucción (" + instante + ")");
        if (dispositivo == null || operacion == null) throw new ParametroInvalidoException("Falta el dispositivo o la operación del pedido de E/S");
        if (duracion < 1) throw new ParametroInvalidoException("La duración de una E/S debe ser ≥ 1 tick (" + duracion + ")");
    }
}
