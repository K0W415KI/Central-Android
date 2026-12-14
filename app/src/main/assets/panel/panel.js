"use strict";
// Panel de administración de la Central. Todo el texto se pone con textContent (nunca innerHTML con datos).

const $ = (id) => document.getElementById(id);
const CLAVE = "central.clave";
let equipos = [];        // configuración (admin/equipos) + estado (equipos)
let editando = null;     // id del equipo en el diálogo, o null si es nuevo
let qrUrl = null;
let temporizador = null;

// La clave llega en el fragmento (#clave=…) desde el QR de la Central: se guarda sólo en esta pestaña y se borra de la barra.
function tomarClaveDelEnlace() {
  const m = location.hash.match(/clave=([^&]+)/);
  if (m) {
    sessionStorage.setItem(CLAVE, decodeURIComponent(m[1]));
    history.replaceState(null, "", location.pathname);
  }
}

class ErrorApi extends Error {
  constructor(estado, datos) { super(datos?.detalle || datos?.error || `error ${estado}`); this.estado = estado; this.datos = datos; }
}

async function api(metodo, ruta, cuerpo) {
  const clave = sessionStorage.getItem(CLAVE);
  const opciones = { method: metodo, headers: { Authorization: `Bearer ${clave}` }, cache: "no-store" };
  if (cuerpo !== undefined) {
    opciones.headers["Content-Type"] = "application/json";
    opciones.body = JSON.stringify(cuerpo);
  }
  const r = await fetch(ruta, opciones);
  if (r.status === 401 || r.status === 403) { salir("La clave no es válida o cambió."); throw new ErrorApi(r.status); }
  if (r.status === 429) throw new ErrorApi(429, { detalle: "Demasiados intentos con una clave errónea. Esperá un minuto." });
  const tipo = r.headers.get("Content-Type") || "";
  const datos = tipo.includes("json") ? await r.json() : await r.blob();
  if (!r.ok) throw new ErrorApi(r.status, datos);
  return datos;
}

function mostrar(vista) {
  $("entrar").hidden = vista !== "entrar";
  $("panel").hidden = vista !== "panel";
}

function salir(motivo) {
  sessionStorage.removeItem(CLAVE);
  clearInterval(temporizador);
  mostrar("entrar");
  const e = $("error-entrar");
  e.hidden = !motivo;
  e.textContent = motivo || "";
}

function avisar(texto, ok = false) {
  const a = $("aviso");
  a.textContent = texto;
  a.classList.toggle("ok", ok);
  a.hidden = false;
  clearTimeout(avisar.t);
  avisar.t = setTimeout(() => { a.hidden = true; }, 6000);
}

// ---------- Carga ----------

async function cargar() {
  try {
    // Sólo la configuración de la Central: encender y ver el estado de cada PC es tarea de WOL y del Monitor.
    const [info, config] = await Promise.all([api("GET", "/api/v1/admin/central"), api("GET", "/api/v1/admin/equipos")]);
    equipos = config.equipos;
    pintarInfo(info);
    pintarEquipos();
  } catch (e) {
    if (e.estado !== 401 && e.estado !== 403) avisar(`No se pudo actualizar: ${e.message}`);
  }
}

function el(tag, clase, texto) {
  const n = document.createElement(tag);
  if (clase) n.className = clase;
  if (texto !== undefined) n.textContent = texto;
  return n;
}

function pintarEquipos() {
  const lista = $("equipos");
  lista.replaceChildren();
  $("sin-equipos").hidden = equipos.length > 0;
  for (const e of equipos) {
    const t = el("article", "tarjeta equipo");
    const izq = el("div");
    izq.append(el("h3", null, e.nombre));
    const chequeo = e.monitor ? "Con Monitor del sistema" : e.ip ? `Estado por ${e.ip}:${e.puerto}` : "Sin chequeo de estado";
    izq.append(el("div", "detalle mono", e.mac));
    izq.append(el("div", "detalle", chequeo));

    const botones = el("div", "botones");
    const editar = el("button", "secundario", "Editar");
    editar.addEventListener("click", () => abrirEquipo(e));
    const quitar = el("button", "peligro", "Quitar");
    quitar.addEventListener("click", () => quitarEquipo(e));
    botones.append(editar, quitar);

    t.append(izq, botones);
    lista.append(t);
  }
}

const fecha = (ms) => new Date(ms).toLocaleString("es-AR", { dateStyle: "short", timeStyle: "short", hour12: false });
const hora = (ms) => new Date(ms).toLocaleTimeString("es-AR", { hour: "2-digit", minute: "2-digit", hour12: false });

function pintarInfo(i) {
  $("titulo").textContent = `Central · ${i.nombre}`;
  document.title = `Central · ${i.nombre}`;
  const dl = $("info");
  dl.replaceChildren();
  const fila = (k, v, malo = false) => { dl.append(el("dt", null, k)); dl.append(el("dd", malo ? "malo" : null, v)); };
  const ts = i.direcciones.find((d) => d.startsWith("100."));
  const casa = i.direcciones.find((d) => !d.startsWith("100."));
  fila("Modelo", `${i.nombre} · Android ${i.android}`);
  fila("Versión", i.version);
  fila("Tailscale", ts || "inactivo", !ts);
  fila("En casa", casa ? `${casa} · puerto ${i.puerto}` : "sin Wi-Fi", !casa);
  fila("Activa desde", fecha(i.activaDesde));
  const s = i.salud || {};
  if (s.senalWifi != null) {
    const calidad = s.senalWifi >= -60 ? "buena" : s.senalWifi >= -72 ? "regular" : "débil";
    fila("Señal Wi-Fi", `${s.senalWifi} dBm · ${calidad}`, s.senalWifi < -72);
  }
  if (s.encendidoDesde) fila("Encendido desde", fecha(s.encendidoDesde));
  pintarSalud(i);
  const b = i.bateria;
  if (b) {
    fila("Batería", `${b.nivel ?? "?"} %${b.enchufada ? " · enchufada" : " · SIN CARGADOR"}`, !b.enchufada);
    if (b.temperatura != null) fila("Temperatura", `${b.temperatura.toFixed(1)} °C`, b.temperatura >= 40);
    fila("Salud", b.salud, b.salud !== "buena" && b.salud !== "desconocida");
  }
  const ol = $("accesos");
  ol.replaceChildren();
  if (!i.accesos.length) ol.append(el("li", "suave", "Todavía nadie se conectó."));
  for (const a of i.accesos) {
    const li = el("li");
    li.append(el("span", "mono", hora(a.hora)));
    li.append(el("span", null, `${a.panel ? "Panel" : "Celular"} · ${a.metodo} ${a.ruta}`));
    li.append(el("span", "via", `${a.tailscale ? "Tailscale" : "en casa"} · ${a.ip}`));
    ol.append(li);
  }
}

/** Lo que puede hacer que la Central deje de atender, de lo más grave a lo menos. */
function pintarSalud(i) {
  const s = i.salud || {};
  const b = i.bateria || {};
  const problemas = [];
  if (s.desbloqueado === false) problemas.push(["grave", "El celular se reinició y nadie puso el PIN: la Central atiende en casa, pero Tailscale no arranca hasta desbloquearlo."]);
  if (s.tailscale === false) problemas.push(["grave", "Tailscale no está conectado: desde afuera no se llega a la Central."]);
  if (s.wifi === false) problemas.push(["grave", "El celular no está en el Wi-Fi de casa: no puede encender las PC."]);
  if (s.sinRestriccionBateria === false) problemas.push(["grave", "Android puede cortar la Central para ahorrar batería: permitile funcionar sin restricciones."]);
  if (b.enchufada === false) problemas.push(["", "El celular está desenchufado."]);
  if (b.temperatura != null && b.temperatura >= 40) problemas.push(["", `La batería está a ${b.temperatura.toFixed(1)} °C: revisá que no esté al sol ni tapado.`]);
  if (b.salud && b.salud !== "buena" && b.salud !== "desconocida") problemas.push(["grave", `Batería ${b.salud}: revisala (si se infla, desenchufala).`]);
  if (s.senalWifi != null && s.senalWifi < -80) problemas.push(["", "La señal del Wi-Fi es muy débil: acercalo al router."]);
  const ul = $("salud");
  ul.replaceChildren();
  if (!problemas.length) { ul.append(el("li", "ok", "Todo en orden")); return; }
  for (const [clase, texto] of problemas) ul.append(el("li", clase || null, texto));
}

// ---------- Acciones ----------

async function quitarEquipo(e) {
  if (!confirm(`¿Quitar ${e.nombre}? No vas a poder encenderla desde afuera hasta que la vuelvas a cargar.`)) return;
  try {
    await api("DELETE", `/api/v1/admin/equipos/${encodeURIComponent(e.id)}`);
    equipos = equipos.filter((x) => x.id !== e.id);
    pintarEquipos();
    avisar(`Se quitó ${e.nombre}.`, true);
  } catch (err) { avisar(`No se pudo quitar: ${err.message}`); }
}

function abrirEquipo(e) {
  editando = e ? e.id : null;
  $("titulo-equipo").textContent = e ? `Editar ${e.nombre}` : "Nuevo equipo";
  $("e-nombre").value = e?.nombre || "";
  $("e-mac").value = e?.mac || "";
  $("e-ip").value = e?.ip || "";
  $("e-puerto").value = e?.puerto || 3389;
  $("e-monitor").hidden = !e?.monitor;
  $("error-equipo").hidden = true;
  $("dialogo-equipo").showModal();
}

async function guardarEquipo(ev) {
  ev.preventDefault();
  const cuerpo = {
    nombre: $("e-nombre").value.trim(), mac: $("e-mac").value.trim(),
    ip: $("e-ip").value.trim(), puerto: Number($("e-puerto").value) || 3389,
  };
  try {
    if (editando) await api("PUT", `/api/v1/admin/equipos/${encodeURIComponent(editando)}`, cuerpo);
    else await api("POST", "/api/v1/admin/equipos", cuerpo);
    $("dialogo-equipo").close();
    avisar(`${cuerpo.nombre} quedó guardada.`, true);
    cargar();
  } catch (err) {
    $("error-equipo").textContent = err.message;
    $("error-equipo").hidden = false;
  }
}

async function guardarDesdeMonitor(ev) {
  ev.preventDefault();
  try {
    const e = await api("POST", "/api/v1/admin/equipos", { enlace: $("m-enlace").value.trim() });
    $("dialogo-monitor").close();
    avisar(`${e.nombre} quedó guardada con su Monitor.`, true);
    cargar();
  } catch (err) {
    $("error-monitor").textContent = err.message;
    $("error-monitor").hidden = false;
  }
}

async function verQr() {
  try {
    const png = await api("GET", "/api/v1/admin/vinculo.png");
    if (qrUrl) URL.revokeObjectURL(qrUrl);
    qrUrl = URL.createObjectURL(png);
    $("qr").src = qrUrl;
    $("qr").hidden = false;
    $("ver-qr").textContent = "Ocultar código";
  } catch (err) { avisar(`No se pudo mostrar el código: ${err.message}`); }
}

function alternarQr() {
  if ($("qr").hidden) return verQr();
  $("qr").hidden = true;
  $("ver-qr").textContent = "Mostrar código";
}

async function cambiarClaveCelulares() {
  if (!confirm("¿Cambiar la clave de los celulares? Los que ya están vinculados van a tener que volver a escanear el código.")) return;
  try {
    await api("POST", "/api/v1/admin/vinculo/clave");
    avisar("Clave nueva. Volvé a vincular los celulares con este código.", true);
    verQr();
  } catch (err) { avisar(`No se pudo cambiar la clave: ${err.message}`); }
}

// ---------- Inicio ----------

function entrar() {
  mostrar("panel");
  cargar();
  clearInterval(temporizador);
  temporizador = setInterval(() => { if (!document.hidden) cargar(); }, 15000);
}

document.addEventListener("DOMContentLoaded", () => {
  tomarClaveDelEnlace();
  $("form-entrar").addEventListener("submit", (ev) => {
    ev.preventDefault();
    sessionStorage.setItem(CLAVE, $("clave").value.trim());
    $("clave").value = "";
    entrar();
  });
  $("salir").addEventListener("click", () => salir());
  $("actualizar").addEventListener("click", cargar);
  $("nuevo").addEventListener("click", () => abrirEquipo(null));
  $("desde-monitor").addEventListener("click", () => {
    $("m-enlace").value = ""; $("error-monitor").hidden = true; $("dialogo-monitor").showModal();
  });
  $("form-equipo").addEventListener("submit", guardarEquipo);
  $("form-monitor").addEventListener("submit", guardarDesdeMonitor);
  $("cancelar-equipo").addEventListener("click", () => $("dialogo-equipo").close());
  $("cancelar-monitor").addEventListener("click", () => $("dialogo-monitor").close());
  $("ver-qr").addEventListener("click", alternarQr);
  $("clave-celulares").addEventListener("click", cambiarClaveCelulares);
  document.addEventListener("visibilitychange", () => { if (!document.hidden && !$("panel").hidden) cargar(); });
  // Un enlace con la clave sobre una pestaña ya abierta sólo cambia el fragmento: no recarga la página.
  window.addEventListener("hashchange", () => { tomarClaveDelEnlace(); if (sessionStorage.getItem(CLAVE)) entrar(); });
  if (sessionStorage.getItem(CLAVE)) entrar(); else mostrar("entrar");
});
