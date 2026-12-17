"use strict";
// Panel de administración de la Central. Todo el texto se pone con textContent (nunca innerHTML con datos).

const $ = (id) => document.getElementById(id);
const LLAVE = "central.llave";   // clave del QR de la Central: sólo en esta pestaña
const TOKEN = "central.token";   // sesión con usuario y contraseña: en esta pestaña, o en el equipo con «Recordar»
let equipos = [];
let editando = null;     // id del equipo en el diálogo, o null si es nuevo
let temporizador = null;

const token = () => sessionStorage.getItem(TOKEN) || localStorage.getItem(TOKEN);
const credencial = () => sessionStorage.getItem(LLAVE) || token();

function guardarToken(t, recordar) {
  sessionStorage.removeItem(TOKEN); localStorage.removeItem(TOKEN);
  (recordar ? localStorage : sessionStorage).setItem(TOKEN, t);
}

function olvidar() {
  sessionStorage.removeItem(LLAVE); sessionStorage.removeItem(TOKEN); localStorage.removeItem(TOKEN);
}

// La clave llega en el fragmento (#clave=…) desde el QR de la Central: se guarda sólo en esta pestaña y se borra de la barra.
function tomarClaveDelEnlace() {
  const m = location.hash.match(/clave=([^&]+)/);
  if (m) {
    sessionStorage.setItem(LLAVE, decodeURIComponent(m[1]));
    history.replaceState(null, "", location.pathname);
  }
}

class ErrorApi extends Error {
  constructor(estado, datos) { super(datos?.detalle || datos?.error || `error ${estado}`); this.estado = estado; this.datos = datos; }
}

async function pedir(metodo, ruta, cuerpo, conCredencial) {
  const opciones = { method: metodo, headers: {}, cache: "no-store" };
  if (conCredencial) opciones.headers.Authorization = `Bearer ${credencial()}`;
  if (cuerpo !== undefined) {
    opciones.headers["Content-Type"] = "application/json";
    opciones.body = JSON.stringify(cuerpo);
  }
  const r = await fetch(ruta, opciones);
  const tipo = r.headers.get("Content-Type") || "";
  const datos = tipo.includes("json") ? await r.json() : await r.blob();
  if (r.status === 429) {
    // Sólo el bloqueo de la dirección (un minuto). El de un usuario no se distingue de una contraseña mala: avisarlo
    // delataría que ese usuario existe.
    throw new ErrorApi(429, { detalle: "Demasiados intentos fallidos desde este equipo. Esperá un minuto." });
  }
  if (!r.ok) throw new ErrorApi(r.status, datos);
  return datos;
}

/** Pedido con la sesión (o la clave del QR). Si ya no vale, vuelve a la pantalla de entrada. */
async function api(metodo, ruta, cuerpo) {
  try {
    return await pedir(metodo, ruta, cuerpo, true);
  } catch (e) {
    if (e.estado === 401 || (e.estado === 403 && e.datos?.error === "solo_administracion")) salir("La sesión venció o la contraseña cambió. Entrá de nuevo.");
    throw e;
  }
}

function mostrar(vista) {
  for (const v of ["entrar", "crear", "panel"]) $(v).hidden = vista !== v;
}

async function salir(motivo) {
  clearInterval(temporizador);
  const t = token();
  if (t && !motivo) pedir("DELETE", "/api/v1/admin/sesion", undefined, true).catch(() => {});
  olvidar();
  await pantallaEntrar();
  const e = $("error-entrar");
  e.hidden = !motivo;
  e.textContent = motivo || "";
}

async function pantallaEntrar() {
  let hay = true;
  try { hay = (await pedir("GET", "/api/v1/sesion")).hayUsuario; } catch { /* sin conexión: se muestra igual */ }
  $("sin-usuario").hidden = hay;
  $("form-entrar").hidden = !hay;
  mostrar("entrar");
  if (hay) $("usuario").focus();
}

async function iniciarSesion(usuario, contrasena, recordar) {
  const s = await pedir("POST", "/api/v1/sesion", { usuario, contrasena, recordar });
  sessionStorage.removeItem(LLAVE);
  guardarToken(s.token, recordar);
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
    const [info, config, cuenta, act, cams, disp, g] = await Promise.all([
      api("GET", "/api/v1/admin/central"), api("GET", "/api/v1/admin/equipos"), api("GET", "/api/v1/admin/usuario"),
      api("GET", "/api/v1/admin/actualizacion"), api("GET", "/api/v1/admin/camaras"), api("GET", "/api/v1/admin/dispositivos"),
      api("GET", "/api/v1/grupo"),
    ]);
    equipos = config.equipos;
    camaras = cams.camaras;
    miembros = g.miembros || [];
    pintarInfo(info);
    pintarEquipos();
    pintarCamaras();
    pintarCuenta(cuenta);
    pintarPersonas(info);
    pintarDispositivos(disp.dispositivos);
    pintarActualizacion(act);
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
  if (i.grupoIlegible) problemas.push(["grave", "La Central no pudo leer las personas de la casa: nadie puede entrar, unirse ni vincularse hasta resolverlo. Guardó una copia de lo que había; no la reinstales ni borres sus datos."]);
  const sinUso = i.administradoresSinUso || [];
  if (sinUso.length) problemas.push(["", textoSinUso(sinUso, i.diasSinUso)]);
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

// ---------- Cámaras ----------

let camaras = [];
let editandoCamara = null;

function pintarCamaras() {
  const lista = $("camaras");
  lista.replaceChildren();
  $("sin-camaras").hidden = camaras.length > 0;
  for (const c of camaras) {
    const t = el("article", "tarjeta equipo");
    const izq = el("div");
    izq.append(el("h3", null, c.nombre));
    izq.append(el("div", "detalle mono", `${c.host} · RTSP ${c.puertoRtsp} · ONVIF ${c.puertoOnvif}`));
    izq.append(el("div", "detalle", c.usuario ? `Usuario ${c.usuario}${c.tieneContrasena ? " · con contraseña" : " · sin contraseña"}` : "Sin usuario"));
    const botones = el("div", "botones");
    const editar = el("button", "secundario", "Editar");
    editar.addEventListener("click", () => abrirCamara(c));
    const quitar = el("button", "peligro", "Quitar");
    quitar.addEventListener("click", () => quitarCamara(c));
    botones.append(editar, quitar);
    t.append(izq, botones);
    lista.append(t);
  }
}

function abrirCamara(c) {
  editandoCamara = c ? c.id : null;
  $("titulo-camara").textContent = c ? `Editar ${c.nombre}` : "Nueva cámara";
  $("k-nombre").value = c?.nombre || "";
  $("k-host").value = c?.host || "";
  $("k-usuario").value = c?.usuario || "";
  $("k-contrasena").value = "";
  $("k-contrasena").placeholder = c?.tieneContrasena ? "Dejala vacía para no cambiarla" : "";
  $("k-rtsp").value = c?.puertoRtsp || 554;
  $("k-onvif").value = c?.puertoOnvif || 80;
  $("error-camara").hidden = true;
  $("dialogo-camara").showModal();
}

/** Id estable a partir del nombre: «Cámara del frente» → «camara-del-frente-x7k2». */
function idNuevo(nombre) {
  const base = nombre.normalize("NFD").replace(/[̀-ͯ]/g, "").toLowerCase().replace(/[^a-z0-9]+/g, "-").replace(/^-|-$/g, "").slice(0, 40) || "camara";
  return `${base}-${Math.random().toString(36).slice(2, 6)}`;
}

async function guardarCamara(ev) {
  ev.preventDefault();
  const nombre = $("k-nombre").value.trim();
  const cuerpo = {
    id: editandoCamara || idNuevo(nombre), nombre, host: $("k-host").value.trim(), usuario: $("k-usuario").value.trim(),
    puertoRtsp: Number($("k-rtsp").value) || 554, puertoOnvif: Number($("k-onvif").value) || 80,
  };
  const pass = $("k-contrasena").value;
  if (pass) cuerpo.contrasena = pass;
  try {
    await api("POST", "/api/v1/admin/camaras", cuerpo);
    $("dialogo-camara").close();
    $("k-contrasena").value = "";
    avisar(`${nombre} quedó guardada.`, true);
    cargar();
  } catch (e) { $("error-camara").textContent = e.message; $("error-camara").hidden = false; }
}

async function quitarCamara(c) {
  if (!confirm(`¿Quitar ${c.nombre}? Los celulares dejan de verla.`)) return;
  try { await api("DELETE", `/api/v1/admin/camaras/${encodeURIComponent(c.id)}`); avisar(`Se quitó ${c.nombre}.`, true); cargar(); }
  catch (e) { avisar(`No se pudo quitar: ${e.message}`); }
}

// ---------- Personas ----------

let miembros = [];
let personaPanel = null;   // la persona de esta sesión del panel (null con el código de la Central o la cuenta vieja)

const cuantosAdmin = () => miembros.filter((m) => m.admin).length;
const ultimoUso = (m) => Math.max(0, ...(m.dispositivos || []).map((d) => d.ultimo || 0));
const cuando = (ms) => (ms ? fecha(ms) : "nunca");

/** «Juan (sin dispositivos), Ana (sin uso desde 01/12/26 10:00)». */
function textoSinUso(lista, dias) {
  const quienes = lista.map((a) => a.motivo === "sin_dispositivos" ? `${a.nombre} (sin dispositivos)` : `${a.nombre} (sin uso desde ${cuando(a.ultimo)})`).join(", ");
  return `Hay administradores sin dispositivos o sin uso hace más de ${dias || 7} días: ${quienes}. Si es un registro viejo, nombrá a quien corresponde en «Personas» y sacalo.`;
}

/** Lo que puede ver y usar, en palabras (con los nombres de los equipos y las cámaras). */
function resumenPermisos(m) {
  if (m.admin) return "Ve y usa todo (administra).";
  const p = m.permisos || {};
  const nombres = (ids, lista) => ids.map((id) => lista.find((x) => x.id === id)?.nombre || id).join(", ");
  const partes = [];
  partes.push(p.equipos === "todos" ? "todos los equipos" : p.equipos?.length ? `equipos: ${nombres(p.equipos, equipos)}` : "ningún equipo");
  partes.push(p.camaras === "todas" ? "todas las cámaras" : p.camaras?.length ? `cámaras: ${nombres(p.camaras, camaras)}` : "ninguna cámara");
  partes.push(p.monitor ? "ve el Monitor" : "sin Monitor");
  partes.push(p.presencia ? "ve quién está en casa" : "no ve quién está en casa");
  return partes.join(" · ").replace(/^./, (c) => c.toUpperCase()) + ".";
}

/** Los dispositivos de una persona: modelo, vinculado y último uso (o «Sin dispositivos», en ámbar). */
function listaDispositivos(m) {
  const ul = el("ul", "disp");
  const lista = [...(m.dispositivos || [])].sort((a, b) => (b.ultimo || 0) - (a.ultimo || 0));
  if (!lista.length) ul.append(el("li", "ninguno", "Sin dispositivos"));
  for (const d of lista) {
    const li = el("li");
    li.append(el("div", null, d.modelo || "Dispositivo"));
    li.append(el("small", null, `Vinculado ${cuando(d.creado)} · último uso ${cuando(d.ultimo)}`));
    ul.append(li);
  }
  return ul;
}

/** Ficha de una persona: nombre, etiquetas (rol, vos, sin dispositivos), usuario, permisos y dispositivos. */
function ficha(m, conPermisos = true) {
  const f = el("div", "ficha-persona");
  const cabeza = el("div", "cabeza");
  cabeza.append(el("h3", null, m.nombre));
  cabeza.append(el("span", m.admin ? "etiqueta admin" : "etiqueta", m.admin ? "Administra" : "Miembro"));
  if (m.id === personaPanel) cabeza.append(el("span", "etiqueta vos", "Vos (esta sesión)"));
  if (!(m.dispositivos || []).length) cabeza.append(el("span", "etiqueta alerta", "Sin dispositivos"));
  f.append(cabeza);
  f.append(el("div", "detalle", m.usuario ? `Usuario: ${m.usuario}` : "Sin usuario todavía"));
  if (conPermisos) f.append(el("div", "detalle", resumenPermisos(m)));
  f.append(listaDispositivos(m));
  return f;
}

function pintarPersonas(info) {
  const lista = $("personas");
  lista.replaceChildren();
  $("sin-personas").hidden = miembros.length > 0;
  const sinUso = info.administradoresSinUso || [];
  $("aviso-admins").hidden = !sinUso.length;
  $("aviso-admins").textContent = sinUso.length ? textoSinUso(sinUso, info.diasSinUso) : "";
  const admins = cuantosAdmin();
  const orden = [...miembros].sort((a, b) => (b.admin - a.admin) || (ultimoUso(b) - ultimoUso(a)));
  for (const m of orden) {
    const t = el("article", "tarjeta persona");
    t.append(ficha(m));
    const botones = el("div", "botones");
    const unicoAdmin = m.admin && admins === 1;
    const rol = el("button", m.admin ? "secundario" : "primario", m.admin ? "Quitar administrador" : "Nombrar administrador");
    if (unicoAdmin) { rol.disabled = true; rol.title = "Es la única persona que administra: nombrá a otra antes."; }
    rol.addEventListener("click", () => cambiarRol(m, !m.admin));
    const sacar = el("button", "peligro", "Sacar de la casa");
    if (m.admin && admins === 1 && miembros.length > 1) { sacar.disabled = true; sacar.title = "Es la única persona que administra: nombrá a otra antes."; }
    sacar.addEventListener("click", () => sacarPersona(m));
    botones.append(rol, sacar);
    if (unicoAdmin) t.append(el("small", "suave", "Es la única persona que administra: para quitarle el rol o sacarla, nombrá a otra antes."));
    t.append(botones);
    lista.append(t);
  }
}

/**
 * Confirmación con la ficha de la persona (nombre, modelo y último uso de cada dispositivo): así no se elige a otra por
 * error. `acciones`: [{texto, clase, hacer}]; `hacer` devuelve true si salió bien (cierra el diálogo).
 */
function confirmarPersona({ titulo, persona, textos = [], advertencias = [], acciones }) {
  const d = $("dialogo-persona");
  $("pe-titulo").textContent = titulo;
  const f = $("pe-ficha");
  f.replaceChildren(ficha(persona, false));
  const t = $("pe-textos");
  t.replaceChildren();
  for (const a of advertencias) t.append(el("p", "advertencia", a));
  for (const x of textos) t.append(el("p", null, x));
  const err = $("error-persona");
  err.hidden = true;
  const b = $("pe-botones");
  b.replaceChildren();
  const cancelar = el("button", "texto", "Cancelar");
  cancelar.type = "button";
  cancelar.addEventListener("click", () => d.close());
  b.append(cancelar);
  for (const a of acciones) {
    const boton = el("button", a.clase || "primario", a.texto);
    boton.type = "button";
    boton.addEventListener("click", async () => {
      for (const x of b.querySelectorAll("button")) x.disabled = true;
      try {
        if (await a.hacer()) d.close();
      } catch (e) {
        err.textContent = e.datos?.error === "ultimo_admin" ? "La casa necesita al menos un administrador: nombrá a otra persona antes." : e.message;
        err.hidden = false;
      } finally {
        for (const x of b.querySelectorAll("button")) x.disabled = false;
      }
    });
    b.append(boton);
  }
  d.showModal();
}

function cambiarRol(m, admin) {
  const propio = m.id === personaPanel && !admin;
  confirmarPersona({
    titulo: admin ? `¿Nombrar a ${m.nombre} administrador?` : `¿Quitarle el rol de administrador a ${m.nombre}?`,
    persona: m,
    advertencias: propio ? ["Sos vos: al quitarte el rol, este panel se cierra (el panel es sólo para quienes administran)."] : [],
    textos: [admin ? "Va a poder invitar, sacar gente y cambiar la Central desde Umbral y desde este panel." : "Deja de poder invitar y administrar. Sigue en la casa con sus permisos."],
    acciones: [{
      texto: admin ? `Nombrar a ${m.nombre}` : "Quitarle el rol",
      clase: admin ? "primario" : "peligro",
      hacer: async () => {
        await pedir("PUT", `/api/v1/grupo/${encodeURIComponent(m.id)}`, { admin }, true);
        if (propio) { $("dialogo-persona").close(); salir("Ya no administrás la casa: el panel se cerró."); return false; }
        avisar(admin ? `${m.nombre} ahora administra la casa.` : `${m.nombre} ya no administra la casa.`, true);
        cargar();
        return true;
      },
    }],
  });
}

function sacarPersona(m, extra = []) {
  const propio = m.id === personaPanel;
  confirmarPersona({
    titulo: `¿Sacar a ${m.nombre} de la casa?`,
    persona: m,
    advertencias: [
      ...extra,
      ...(m.admin ? [`${m.nombre} administra la casa: deja de hacerlo al salir.`] : []),
      ...(propio ? ["Sos vos: este panel se cierra."] : []),
    ],
    textos: ["Todos sus dispositivos dejan de entrar. Para volver va a necesitar una invitación nueva.",
      "Acordate de dejar de compartirle la Central en Tailscale si corresponde."],
    acciones: [{
      texto: `Sacar a ${m.nombre}`, clase: "peligro",
      hacer: async () => {
        await pedir("DELETE", `/api/v1/grupo/${encodeURIComponent(m.id)}`, undefined, true);
        if (propio) { $("dialogo-persona").close(); salir("Saliste de la casa: el panel se cerró."); return false; }
        avisar(`${m.nombre} ya no es parte de la casa.`, true);
        cargar();
        return true;
      },
    }],
  });
}

// ---------- Dispositivos vinculados ----------

/**
 * Revocar con la ficha de la persona. Si es su último dispositivo lo dice y ofrece sacarla de la casa; si además
 * administra, lo advierte (sin dispositivos sigue administrando y cuenta como administradora).
 */
function revocarDispositivo(d) {
  const m = miembros.find((x) => x.id === d.persona) ||
    { id: d.persona, nombre: d.nombre, admin: d.admin, usuario: null, dispositivos: [d] };
  const advertencias = [];
  const textos = [];
  const acciones = [];
  const revocar = async () => {
    const r = await pedir("DELETE", `/api/v1/admin/dispositivos/${encodeURIComponent(d.id)}`, undefined, true);
    avisar(r.personaSacada ? `Se revocó ${d.modelo} y ${m.nombre} salió de la casa.`
      : r.sinDispositivos ? `Se revocó ${d.modelo}. ${m.nombre} se quedó sin dispositivos.` : `Se revocó ${d.modelo}.`, !r.sinDispositivos || r.personaSacada);
    cargar();
    return true;
  };
  const admins = cuantosAdmin();
  if (d.unico && !d.tieneUsuario) {
    // Sin usuario no podría volver a entrar: la Central la saca de la casa junto con su último dispositivo.
    advertencias.push(`Es el único dispositivo de ${m.nombre} y no tiene usuario: al revocarlo, ${m.nombre} sale de la casa.`);
    if (d.admin) advertencias.push(admins === 1 && miembros.length > 1
      ? `${m.nombre} es la única persona que administra: nombrá a otra antes.`
      : `${m.nombre} administra la casa: deja de hacerlo.`);
    acciones.push({ texto: `Revocar y sacar a ${m.nombre}`, clase: "peligro", hacer: revocar });
  } else if (d.unico) {
    advertencias.push(`${m.nombre} se queda sin dispositivos.`);
    if (d.admin) advertencias.push(`${m.nombre} administra la casa: sin dispositivos sigue administrando, y cuenta como administradora aunque nadie la use. Si es un registro viejo, sacala de la casa (si es la única que administra, nombrá a otra persona antes).`);
    textos.push("Con su usuario puede volver a sumar un dispositivo. Si ya no usa la casa, sacala.");
    acciones.push({ texto: "Revocar sólo el dispositivo", clase: "secundario", hacer: revocar });
    acciones.push({ texto: `Sacar a ${m.nombre} de la casa`, clase: "peligro", hacer: async () => {
      await pedir("DELETE", `/api/v1/grupo/${encodeURIComponent(m.id)}`, undefined, true);
      avisar(`${m.nombre} ya no es parte de la casa.`, true);
      cargar();
      return true;
    } });
  } else {
    textos.push("Ese dispositivo deja de entrar; con su usuario puede volver a sumarlo.");
    acciones.push({ texto: "Revocar", clase: "peligro", hacer: revocar });
  }
  confirmarPersona({ titulo: `¿Revocar ${d.modelo} de ${m.nombre}?`, persona: m, advertencias, textos, acciones });
}

function pintarDispositivos(lista) {
  const ul = $("dispositivos");
  ul.replaceChildren();
  if (!lista.length) { ul.append(el("li", "suave", "Ningún dispositivo de la casa todavía.")); return; }
  for (const d of lista) {
    const li = el("li");
    const que = el("div", "que");
    que.append(el("div", null, `${d.nombre} · ${d.modelo}${d.admin ? " · administra" : ""}`));
    que.append(el("small", null, `Vinculado ${cuando(d.creado)} · último uso ${cuando(d.ultimo)}${d.unico ? " · su único dispositivo" : ""}`));
    const b = el("button", "peligro", "Revocar");
    b.addEventListener("click", () => revocarDispositivo(d));
    li.append(que, b);
    ul.append(li);
  }
}

// ---------- Actualizaciones ----------

function pintarActualizacion(a) {
  $("act-texto").textContent = a.disponible
    ? `Versión ${a.actual} · hay una nueva: ${a.disponible}`
    : `Versión ${a.actual} · al día` + (a.ultimaRevision ? ` (revisado ${fecha(a.ultimaRevision)})` : "");
  $("act-estado").textContent = a.enCurso ? "Actualizando…" : (a.estado || "");
  $("act-sola").checked = !!a.automatica;
  $("act-instalar").hidden = !a.disponible || a.enCurso;
  $("act-buscar").disabled = a.enCurso;
}

async function buscarActualizacion() {
  $("act-buscar").disabled = true;
  try { pintarActualizacion(await api("POST", "/api/v1/admin/actualizacion/buscar")); }
  catch (e) { avisar(`No se pudo buscar: ${e.message}`); }
  finally { $("act-buscar").disabled = false; }
}

async function instalarActualizacion() {
  if (!confirm("¿Actualizar la Central ahora? Se reinicia sola y deja de atender unos segundos.")) return;
  try {
    pintarActualizacion(await api("POST", "/api/v1/admin/actualizacion/instalar"));
    avisar("Actualizando: la Central se reinicia sola en un momento.", true);
    setTimeout(cargar, 30000);
  } catch (e) { avisar(`No se pudo actualizar: ${e.message}`); }
}

async function cambiarAutomatica() {
  try { pintarActualizacion(await api("PUT", "/api/v1/admin/actualizacion", { automatica: $("act-sola").checked })); }
  catch (e) { avisar(`No se pudo cambiar: ${e.message}`); }
}

// ---------- Cuenta ----------

let usuarioActual = null;

function pintarCuenta(c) {
  usuarioActual = c.usuario;
  personaPanel = c.persona || null;
  const como = c.rol === "ADMIN" ? "con el código de la Central" : token() && localStorage.getItem(TOKEN) ? "recordada en este equipo" : "en esta pestaña";
  const quien = c.nombre ? `${c.nombre} (${c.usuario})` : c.usuario;
  $("cuenta-texto").textContent = c.usuario
    ? `${quien} · sesión ${como}.${c.personas ? " Es el mismo usuario y contraseña que usás en Umbral." : ""}`
    : "Todavía no hay usuario creado.";
  // Con el código de la Central y personas con usuario no hay sesión propia: no se «cambia» una contraseña, se
  // restablece la de un administrador (el que la olvidó; puede ser el último).
  const conCodigo = c.rol === "ADMIN" && c.personas;
  $("cambiar-contrasena").hidden = !c.usuario || conCodigo;
  $("restablecer-admin").hidden = !conCodigo;
}

/** Los administradores con usuario, para elegir a quién restablecerle la contraseña. */
async function abrirRestablecer() {
  const err = $("error-restablecer");
  $("form-restablecer").reset();
  err.hidden = true;
  const sel = $("r-usuario");
  sel.replaceChildren();
  try {
    const g = await api("GET", "/api/v1/grupo");
    const admins = g.miembros.filter((m) => m.admin && m.usuario);
    for (const m of admins) {
      const o = el("option", null, `${m.nombre} (${m.usuario})`);
      o.value = m.usuario;
      sel.append(o);
    }
    if (!admins.length) { err.textContent = "No hay administradores con usuario."; err.hidden = false; }
  } catch (e) { err.textContent = `No se pudo leer la lista: ${e.message}`; err.hidden = false; }
  $("dialogo-restablecer").showModal();
}

async function restablecerAdmin(ev) {
  ev.preventDefault();
  const err = $("error-restablecer");
  const usuario = $("r-usuario").value;
  const nueva = $("r-nueva").value;
  if (!usuario) { err.textContent = "Elegí un administrador."; err.hidden = false; return; }
  if (nueva !== $("r-repetir").value) { err.textContent = "Las dos contraseñas nuevas no coinciden."; err.hidden = false; return; }
  try {
    // Con el código de la Central no se pide la actual (Api.cambiarUsuario → Grupo.restablecerAdministrador).
    await api("POST", "/api/v1/admin/usuario", { usuario, contrasena: nueva });
    $("dialogo-restablecer").close();
    avisar(`Listo: ${usuario} ya puede entrar con la contraseña nueva.`, true);
  } catch (e) { err.textContent = e.message; err.hidden = false; }
}

async function cambiarContrasena(ev) {
  ev.preventDefault();
  const err = $("error-contrasena");
  const nueva = $("p-nueva").value;
  if (nueva !== $("p-repetir").value) { err.textContent = "Las dos contraseñas nuevas no coinciden."; err.hidden = false; return; }
  try {
    await api("POST", "/api/v1/admin/usuario", { usuario: usuarioActual, contrasena: nueva, actual: $("p-actual").value });
    // Cambiarla cierra todas las sesiones: se vuelve a entrar con la nueva, recordando igual que antes.
    if (token()) await iniciarSesion(usuarioActual, nueva, !!localStorage.getItem(TOKEN));
    $("dialogo-contrasena").close();
    avisar("Contraseña cambiada. Las sesiones de otros equipos se cerraron.", true);
    cargar();
  } catch (e) { err.textContent = e.message; err.hidden = false; }
}

async function crearUsuario(ev) {
  ev.preventDefault();
  const err = $("error-crear");
  const usuario = $("c-usuario").value.trim();
  const contrasena = $("c-contrasena").value;
  if (contrasena !== $("c-repetir").value) { err.textContent = "Las dos contraseñas no coinciden."; err.hidden = false; return; }
  try {
    await pedir("POST", "/api/v1/admin/usuario", { usuario, contrasena }, true);
    await iniciarSesion(usuario, contrasena, $("c-recordar").checked);
    $("form-crear").reset();
    entrar();
    avisar(`Listo: desde ahora entrás como ${usuario}.`, true);
  } catch (e) { err.textContent = e.message; err.hidden = false; }
}

async function entrarConContrasena(ev) {
  ev.preventDefault();
  const err = $("error-entrar");
  try {
    await iniciarSesion($("usuario").value.trim(), $("contrasena").value, $("recordar").checked);
    $("contrasena").value = "";
    err.hidden = true;
    entrar();
  } catch (e) {
    err.textContent = e.estado === 401 ? "Usuario o contraseña incorrectos."
      : e.estado === 403 && e.datos?.error === "solo_administracion" ? "El panel es sólo para quienes administran la casa."
      : e.message;
    err.hidden = false;
  }
}

// ---------- Inicio ----------

function entrar() {
  mostrar("panel");
  cargar();
  clearInterval(temporizador);
  temporizador = setInterval(() => { if (!document.hidden) cargar(); }, 15000);
}

/** Con el QR: si todavía no hay usuario, crearlo; si ya hay, entra directo. Sin QR: la sesión guardada o la pantalla de entrada. */
async function arrancar() {
  tomarClaveDelEnlace();
  if (sessionStorage.getItem(LLAVE)) {
    let hay = true;
    try { hay = (await pedir("GET", "/api/v1/sesion")).hayUsuario; } catch { /* se intenta igual */ }
    if (!hay) { mostrar("crear"); $("c-usuario").focus(); return; }
    return entrar();
  }
  if (token()) return entrar();
  pantallaEntrar();
}

document.addEventListener("DOMContentLoaded", () => {
  $("form-entrar").addEventListener("submit", entrarConContrasena);
  $("form-crear").addEventListener("submit", crearUsuario);
  $("form-contrasena").addEventListener("submit", cambiarContrasena);
  $("cambiar-contrasena").addEventListener("click", () => {
    $("form-contrasena").reset(); $("p-usuario").value = usuarioActual || ""; $("error-contrasena").hidden = true;
    $("dialogo-contrasena").showModal();
  });
  $("cancelar-contrasena").addEventListener("click", () => $("dialogo-contrasena").close());
  $("restablecer-admin").addEventListener("click", abrirRestablecer);
  $("form-restablecer").addEventListener("submit", restablecerAdmin);
  $("cancelar-restablecer").addEventListener("click", () => $("dialogo-restablecer").close());
  $("cerrar-sesion").addEventListener("click", () => salir());
  $("nueva-camara").addEventListener("click", () => abrirCamara(null));
  $("form-camara").addEventListener("submit", guardarCamara);
  $("cancelar-camara").addEventListener("click", () => $("dialogo-camara").close());
  $("act-buscar").addEventListener("click", buscarActualizacion);
  $("act-instalar").addEventListener("click", instalarActualizacion);
  $("act-sola").addEventListener("change", cambiarAutomatica);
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
  document.addEventListener("visibilitychange", () => { if (!document.hidden && !$("panel").hidden) cargar(); });
  // Un enlace con la clave sobre una pestaña ya abierta sólo cambia el fragmento: no recarga la página.
  window.addEventListener("hashchange", arrancar);
  arrancar();
});
