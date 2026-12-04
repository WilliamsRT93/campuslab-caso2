import { useState } from 'react';
import { api } from '../api';
import { ProbarColasPanel } from './ProbarColasPanel';

type Resultado = { ok: boolean; mensaje: string };

/**
 * Demo de colas muertas (DLQ) para el usuario Admin.
 * No llama a un endpoint nuevo: reutiliza la creacion/cambio de estado de reserva ya
 * existente con nombre="FORZAR_FALLO" -- el mismo valor que los listeners del backend
 * (EmailListener/PrepListener/VoucherListener) detectan para hacer NACK sin reencolar y
 * mandar el mensaje a su DLQ real.
 */
export function MensajeriaPanel() {
  const [cargando, setCargando] = useState<'creacion' | 'voucher' | null>(null);
  const [resultado, setResultado] = useState<Resultado | null>(null);

  const forzarFalloCreacion = async () => {
    setResultado(null);
    setCargando('creacion');
    try {
      const productos = await api.listarProductos();
      if (productos.length === 0) {
        setResultado({ ok: false, mensaje: 'No hay productos en el catalogo para asociar la reserva de prueba.' });
        return;
      }
      const ahora = new Date(Date.now() + 60 * 60 * 1000).toISOString().slice(0, 19);
      const reserva = await api.crearReserva({
        nombre: 'FORZAR_FALLO',
        rut: '11111111-1',
        fecha: ahora,
        productoId: productos[0].id,
      });
      setResultado({
        ok: true,
        mensaje: `Reserva #${reserva.id} creada con payload FORZAR_FALLO -> EmailListener y PrepListener hicieron NACK -> los 2 mensajes cayeron en q.cmd.email.dlq y q.cmd.prep.dlq.`,
      });
    } catch (e) {
      setResultado({ ok: false, mensaje: (e as Error).message });
    } finally {
      setCargando(null);
    }
  };

  const forzarFalloVoucher = async () => {
    setResultado(null);
    setCargando('voucher');
    try {
      const productos = await api.listarProductos();
      if (productos.length === 0) {
        setResultado({ ok: false, mensaje: 'No hay productos en el catalogo para asociar la reserva de prueba.' });
        return;
      }
      const ahora = new Date(Date.now() + 60 * 60 * 1000).toISOString().slice(0, 19);
      const reserva = await api.crearReserva({
        nombre: 'FORZAR_FALLO',
        rut: '11111111-1',
        fecha: ahora,
        productoId: productos[0].id,
      });
      await api.cambiarEstado(reserva.id, 'APROBADA');
      setResultado({
        ok: true,
        mensaje: `Reserva #${reserva.id} aprobada con payload FORZAR_FALLO -> VoucherListener hizo NACK -> el mensaje cayo en q.cmd.voucher.dlq.`,
      });
    } catch (e) {
      setResultado({ ok: false, mensaje: (e as Error).message });
    } finally {
      setCargando(null);
    }
  };

  return (
    <section className="panel">
      <ProbarColasPanel />

      <div className="form-card">
        <h3>🪦 Demo de colas muertas (DLQ)</h3>
        <p className="hint">
          Cada boton crea/cambia de estado una reserva real con el payload especial <code>FORZAR_FALLO</code>.
          El listener correspondiente del backend lo detecta, hace <code>NACK</code> sin reencolar, y RabbitMQ
          enruta el mensaje automaticamente a su cola de mensajes muertos (DLQ) -- sin afectar reservas reales.
          Para ver el resultado, abrir la Management UI de RabbitMQ o el listener <code>monitor-colas.sh</code> en vivo.
        </p>

        <div className="form-actions">
          <button className="btn" disabled={cargando !== null} onClick={() => void forzarFalloCreacion()}>
            {cargando === 'creacion' ? 'Enviando...' : 'Forzar fallo -> DLQ email + preparación'}
          </button>
          <button className="btn" disabled={cargando !== null} onClick={() => void forzarFalloVoucher()}>
            {cargando === 'voucher' ? 'Enviando...' : 'Forzar fallo -> DLQ voucher'}
          </button>
        </div>

        {resultado && (
          <p className={resultado.ok ? 'hint dlq-ok' : 'error'}>{resultado.mensaje}</p>
        )}
      </div>
    </section>
  );
}
