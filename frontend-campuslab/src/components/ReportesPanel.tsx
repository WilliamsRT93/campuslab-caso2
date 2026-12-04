import { useCallback, useEffect, useState } from 'react';
import type { UIEvent } from 'react';
import { api } from '../api';
import { kafkaUiUrl } from '../authConfig';
import type { ConsumerGroupKafka, EventoAuditoria, ReporteReserva, TopicoKafka } from '../api';

type Resultado = { ok: boolean; mensaje: string };

/** Mezcla "nuevos" (pueden traer filas ya conocidas) con "actuales" sin duplicar, mas reciente primero. */
function fusionarPorId<T extends { id: number }>(nuevos: T[], actuales: T[]): T[] {
  const idsActuales = new Set(actuales.map((x) => x.id));
  const agregados = nuevos.filter((n) => !idsActuales.has(n.id));
  if (agregados.length === 0) return actuales;
  return [...actuales, ...agregados].sort((a, b) => b.id - a.id);
}

/**
 * Panel de reportes en tiempo real y registro de auditoria: ambas listas se alimentan del
 * MISMO topico Kafka campuslab.reservas (fuente unica de verdad, publicado por
 * ms-campuslab-reservas), cada una con su propio microservicio consumidor
 * (ms-campuslab-reportes y ms-campuslab-auditoria). Este panel nunca escribe en Kafka directo
 * -- los botones de prueba llaman al administrador de Kafka (mismos casos prefabricados que
 * Swagger).
 */
export function ReportesPanel() {
  const [subTab, setSubTab] = useState<'reportes' | 'auditoria' | 'topologia'>('reportes');
  const [reportes, setReportes] = useState<ReporteReserva[]>([]);
  const [totalReportes, setTotalReportes] = useState(0);
  const [cargandoMasReportes, setCargandoMasReportes] = useState(false);
  const [auditoria, setAuditoria] = useState<EventoAuditoria[]>([]);
  const [totalAuditoria, setTotalAuditoria] = useState(0);
  const [cargandoMasAuditoria, setCargandoMasAuditoria] = useState(false);
  const [topicos, setTopicos] = useState<TopicoKafka[]>([]);
  const [grupos, setGrupos] = useState<ConsumerGroupKafka[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [probando, setProbando] = useState<string | null>(null);
  const [resultado, setResultado] = useState<Resultado | null>(null);
  const [cargaCantidad, setCargaCantidad] = useState(200);
  const [cargaTipo, setCargaTipo] = useState<'VALIDO' | 'MALFORMADO' | 'MIXTO'>('VALIDO');
  const [generandoCarga, setGenerandoCarga] = useState(false);
  const [resultadoCarga, setResultadoCarga] = useState<Resultado | null>(null);

  // Poll cada 3s: trae siempre la primera pagina (las mas recientes) y la fusiona con lo ya
  // cargado por scroll infinito, sin perder las paginas antiguas que el usuario ya trajo.
  const cargar = useCallback(() => {
    api.listarReportes()
      .then((p) => {
        setTotalReportes(p.total);
        setReportes((actuales) => fusionarPorId(p.items, actuales));
      })
      .catch((e: Error) => setError(e.message));
    api.listarAuditoria()
      .then((p) => {
        setTotalAuditoria(p.total);
        setAuditoria((actuales) => fusionarPorId(p.items, actuales));
      })
      .catch((e: Error) => setError(e.message));
    api.listarTopicosKafka().then(setTopicos).catch(() => undefined);
    api.listarConsumerGroupsKafka().then(setGrupos).catch(() => undefined);
  }, []);

  useEffect(() => {
    cargar();
    const id = setInterval(cargar, 3000);
    return () => clearInterval(id);
  }, [cargar]);

  /** Scroll infinito: pide la siguiente pagina de 50 filas mas antiguas que la ultima cargada. */
  const cargarMasReportes = useCallback(() => {
    if (cargandoMasReportes || reportes.length === 0 || reportes.length >= totalReportes) return;
    const cursor = reportes[reportes.length - 1].id;
    setCargandoMasReportes(true);
    api.listarReportes(cursor)
      .then((p) => {
        setTotalReportes(p.total);
        setReportes((previas) => fusionarPorId(p.items, previas));
      })
      .catch((e: Error) => setError(e.message))
      .finally(() => setCargandoMasReportes(false));
  }, [cargandoMasReportes, totalReportes, reportes]);

  const cargarMasAuditoria = useCallback(() => {
    if (cargandoMasAuditoria || auditoria.length === 0 || auditoria.length >= totalAuditoria) return;
    const cursor = auditoria[auditoria.length - 1].id;
    setCargandoMasAuditoria(true);
    api.listarAuditoria(cursor)
      .then((p) => {
        setTotalAuditoria(p.total);
        setAuditoria((previas) => fusionarPorId(p.items, previas));
      })
      .catch((e: Error) => setError(e.message))
      .finally(() => setCargandoMasAuditoria(false));
  }, [cargandoMasAuditoria, totalAuditoria, auditoria]);

  const alHacerScroll = (cargarMas: () => void) => (e: UIEvent<HTMLDivElement>) => {
    const el = e.currentTarget;
    if (el.scrollTop + el.clientHeight >= el.scrollHeight - 80) {
      cargarMas();
    }
  };

  const probar = async (tipoCaso: 'VALIDO' | 'MALFORMADO') => {
    setResultado(null);
    setProbando(tipoCaso);
    try {
      const r = await api.publicarPruebaKafka({ tipoCaso });
      setResultado({ ok: tipoCaso === 'VALIDO', mensaje: r.detalle });
      setTimeout(cargar, 2500);
    } catch (e) {
      setResultado({ ok: false, mensaje: (e as Error).message });
    } finally {
      setProbando(null);
    }
  };

  const generarCarga = async () => {
    setResultadoCarga(null);
    setGenerandoCarga(true);
    try {
      const r = await api.generarCargaKafka({
        cantidadMensajes: cargaCantidad,
        tipoCaso: cargaTipo,
      });
      setResultadoCarga({ ok: true, mensaje: r.detalle });
      setTimeout(cargar, 2000);
    } catch (e) {
      setResultadoCarga({ ok: false, mensaje: (e as Error).message });
    } finally {
      setGenerandoCarga(false);
    }
  };

  return (
    <section className="panel">
      <div>
        <p className="kicker">CampusLab · Operaciones</p>
        <h2 className="titulo-panel">Reportes y auditoria de reservas</h2>
        <p className="hint">
          Ciclo de vida de la reserva, en tiempo real. Esta informacion la alimenta Kafka en
          segundo plano (reservas → <code>campuslab.reservas</code>, un solo topico que leen a
          la vez el panel de reportes y el registro de auditoria); aqui solo se muestra el
          resultado.
        </p>
      </div>

      <nav className="tabs">
        <button className={subTab === 'reportes' ? 'active' : ''} onClick={() => setSubTab('reportes')}>
          Reportes en tiempo real ({totalReportes})
        </button>
        <button className={subTab === 'auditoria' ? 'active' : ''} onClick={() => setSubTab('auditoria')}>
          Auditoria de reservas ({totalAuditoria})
        </button>
        <button className={subTab === 'topologia' ? 'active' : ''} onClick={() => setSubTab('topologia')}>
          Topicos y consumer groups
        </button>
      </nav>

      {error && <p className="error">{error}</p>}

      {subTab === 'reportes' && (
        <>
          <div className="tabla-wrap tabla-scroll" onScroll={alHacerScroll(cargarMasReportes)}>
            <table className="tabla">
              <thead>
                <tr>
                  <th>Reserva</th><th>Nombre</th><th>RUT</th><th>Fecha</th><th>Producto</th><th>Estado</th><th>Recibido</th>
                </tr>
              </thead>
              <tbody>
                {reportes.map((v) => (
                  <tr key={v.id}>
                    <td>#{v.reservaId}</td>
                    <td>{v.nombre}</td>
                    <td>{v.rut}</td>
                    <td>{v.fecha?.replace('T', ' ').slice(0, 16)}</td>
                    <td>#{v.productoId}</td>
                    <td><span className="estado">{v.estado}</span></td>
                    <td>{new Date(v.recibidoEn).toLocaleTimeString()}</td>
                  </tr>
                ))}
                {reportes.length === 0 && (
                  <tr><td colSpan={7} className="hint">Sin reservas registradas todavia.</td></tr>
                )}
              </tbody>
            </table>
          </div>
          <p className="hint">
            {cargandoMasReportes
              ? 'Cargando mas...'
              : reportes.length >= totalReportes && reportes.length > 0
                ? `Mostrando las ${reportes.length} de ${totalReportes}.`
                : `Mostrando ${reportes.length} de ${totalReportes} -- hace scroll para ver mas.`}
          </p>
        </>
      )}

      {subTab === 'auditoria' && (
        <>
          <div className="tabla-wrap tabla-scroll" onScroll={alHacerScroll(cargarMasAuditoria)}>
            <table className="tabla">
              <thead>
                <tr>
                  <th>Reserva</th><th>Nombre</th><th>RUT</th><th>Fecha</th><th>Producto</th><th>Estado</th><th>Registrado</th>
                </tr>
              </thead>
              <tbody>
                {auditoria.map((a) => (
                  <tr key={a.id}>
                    <td>#{a.reservaId}</td>
                    <td>{a.nombre ?? '—'}</td>
                    <td>{a.rut ?? '—'}</td>
                    <td>{a.fecha?.replace('T', ' ').slice(0, 16) ?? '—'}</td>
                    <td>#{a.productoId}</td>
                    <td><span className="badge">{a.estado}</span></td>
                    <td>{new Date(a.registradoEn).toLocaleTimeString()}</td>
                  </tr>
                ))}
                {auditoria.length === 0 && (
                  <tr><td colSpan={7} className="hint">Sin eventos de auditoria todavia.</td></tr>
                )}
              </tbody>
            </table>
          </div>
          <p className="hint">
            {cargandoMasAuditoria
              ? 'Cargando mas...'
              : auditoria.length >= totalAuditoria && auditoria.length > 0
                ? `Mostrando las ${auditoria.length} de ${totalAuditoria}.`
                : `Mostrando ${auditoria.length} de ${totalAuditoria} -- hace scroll para ver mas.`}
          </p>
        </>
      )}

      {subTab === 'topologia' && (
        <>
          {kafkaUiUrl && (
            <p className="hint">
              <a className="btn btn-ghost" href={kafkaUiUrl} target="_blank" rel="noopener noreferrer">
                Abrir Kafka-UI ↗
              </a>{' '}
              para inspeccionar brokers, particiones y mensajes directamente.
            </p>
          )}
          <h4 className="sub-h">Topicos</h4>
          <div className="tabla-wrap">
            <table className="tabla">
              <thead>
                <tr><th>Topico</th><th>Particiones</th><th>Factor replicacion</th><th>Retencion (ms)</th><th>Cleanup policy</th></tr>
              </thead>
              <tbody>
                {topicos.map((t) => (
                  <tr key={t.nombre}>
                    <td>
                      {t.nombre}
                      {t.nombre.endsWith('.dlt') && <span className="badge dlq">DLT</span>}
                    </td>
                    <td>{t.particiones}</td>
                    <td>{t.factorReplicacion}</td>
                    <td>{t.configuracion['retention.ms'] ?? '—'}</td>
                    <td>{t.configuracion['cleanup.policy'] ?? '—'}</td>
                  </tr>
                ))}
                {topicos.length === 0 && (
                  <tr><td colSpan={5} className="hint">Sin topicos creados todavia.</td></tr>
                )}
              </tbody>
            </table>
          </div>

          <h4 className="sub-h">Consumer groups</h4>
          <div className="tabla-wrap">
            <table className="tabla">
              <thead>
                <tr>
                  <th>Group ID</th><th>Estado</th><th>Miembros</th><th>Topicos asignados</th>
                  <th>Consumer lag</th>
                </tr>
              </thead>
              <tbody>
                {grupos.map((g) => (
                  <tr key={g.groupId}>
                    <td>{g.groupId}</td>
                    <td>{g.estado}</td>
                    <td>{g.numeroDeMiembros}</td>
                    <td>{g.topicosAsignados.join(', ') || '—'}</td>
                    <td>
                      <span className={g.lagTotal > 0 ? 'badge dlq' : 'badge'}>{g.lagTotal}</span>
                      {g.detalleLag.length > 0 && (
                        <ul className="lag-detalle">
                          {g.detalleLag.map((l) => (
                            <li key={`${l.topico}-${l.particion}`}>
                              {l.topico}[{l.particion}]: {l.offsetComprometido}/{l.offsetFinal} (lag {l.lag})
                            </li>
                          ))}
                        </ul>
                      )}
                    </td>
                  </tr>
                ))}
                {grupos.length === 0 && (
                  <tr><td colSpan={5} className="hint">Sin consumer groups activos todavia.</td></tr>
                )}
              </tbody>
            </table>
          </div>
        </>
      )}

      <details className="herramientas-prueba">
        <summary>Herramientas de prueba de Kafka (demo tecnica)</summary>

        <div className="form-card">
          <h3>Casos de prueba (Kafka → reportes/auditoria)</h3>
          <p className="hint">
            Cada boton publica un evento de reserva real en Kafka a traves de{' '}
            <code>ms-campuslab-kafka-admin</code> (mismos casos prefabricados disponibles en Swagger,{' '}
            <code>/api/kafka/prueba/publicar</code>). Un solo mensaje alimenta A LA VEZ el panel de
            reportes y el de auditoria (ambos leen el mismo topico). El caso{' '}
            <strong>valido</strong> debe aparecer como fila nueva arriba en pocos segundos en los dos;
            el caso <strong>malformado</strong> no debe generar fila nueva en ninguno -- termina en el
            topico <code>campuslab.reservas.&lt;consumidor&gt;.dlt</code> (revisar con Kafka-UI o{' '}
            <code>kafka-console-consumer</code>).
          </p>
          <div className="form-actions">
            <button className="btn" disabled={probando !== null} onClick={() => void probar('VALIDO')}>
              {probando === 'VALIDO' ? 'Enviando...' : 'Reserva valida'}
            </button>
            <button className="btn btn-ghost" disabled={probando !== null} onClick={() => void probar('MALFORMADO')}>
              {probando === 'MALFORMADO' ? 'Enviando...' : 'Reserva malformada -> DLT'}
            </button>
          </div>
          {resultado && <p className={resultado.ok ? 'hint dlq-ok' : 'error'}>{resultado.mensaje}</p>}
        </div>

        <div className="form-card">
          <h3>Prueba de carga (consumer lag)</h3>
          <p className="hint">
            Publica varios mensajes de reserva EN BURST en <code>campuslab.reservas</code>, sin esperar
            la confirmacion de cada uno. Elija la mezcla: solo validos, solo malformados (todos a la
            DLT) o mixto (mitad y mitad). El <strong>consumer lag</strong> (pestaña "Topicos y consumer
            groups") debe subir de forma visible y volver a 0 segundos despues, a medida que{' '}
            <code>ms-campuslab-reportes</code> y <code>ms-campuslab-auditoria</code> los procesan.
          </p>
          <div className="form-actions">
            <select
              value={cargaTipo}
              disabled={generandoCarga}
              onChange={(e) => setCargaTipo(e.target.value as 'VALIDO' | 'MALFORMADO' | 'MIXTO')}
            >
              <option value="VALIDO">Solo buenas (validas)</option>
              <option value="MALFORMADO">Solo malas (-&gt; DLT)</option>
              <option value="MIXTO">Mixto (mitad y mitad)</option>
            </select>
            <input
              type="number"
              min={1}
              max={2000}
              value={cargaCantidad}
              disabled={generandoCarga}
              onChange={(e) => setCargaCantidad(Number(e.target.value))}
              aria-label="Cantidad de mensajes"
            />
            <button className="btn" disabled={generandoCarga} onClick={() => void generarCarga()}>
              {generandoCarga ? 'Generando...' : `Generar carga (${cargaCantidad} msjs)`}
            </button>
          </div>
          {resultadoCarga && <p className={resultadoCarga.ok ? 'hint dlq-ok' : 'error'}>{resultadoCarga.mensaje}</p>}
        </div>
      </details>
    </section>
  );
}
