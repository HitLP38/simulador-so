package pe.uni.so.planificacion;

import java.util.List;
import pe.uni.so.procesos.Pcb;

/** FCFS: elige al primero de la cola de listos. No expropiativo. */
public class Fcfs implements PoliticaPlanificacion {
    public String nombre() { return "FCFS"; }
    public Pcb elegir(List<Pcb> listos) { return listos.get(0); }
}
