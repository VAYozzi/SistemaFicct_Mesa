package bo.edu.uagrm.ficct.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import bo.edu.uagrm.ficct.api.seguridad.Perfil;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;

/**
 * FEAT-SOL-001 v0.2 (RF-10 a RF-13, RF-15, RF-16; CU-10, CU-11, CU-13, CU-15, CU-16): requisitos
 * verificados, determinación de las autoridades, corrección, anulación, fechas de recepción y
 * comparación por PPA y cupos. Datos ficticios.
 */
class ResolucionSolicitudesTests extends PruebaIntegracionApi {

  private LocalDate hoy() {
    return LocalDate.ofInstant(reloj.instant(), ZoneId.of("America/La_Paz"));
  }

  private ResultActions enviar(MockHttpSession sesion, String ruta, Map<String, ?> datos)
      throws Exception {
    return mvc.perform(
        post(ruta)
            .session(sesion)
            .with(csrf())
            .contentType(MediaType.APPLICATION_JSON)
            .content(cuerpo(datos)));
  }

  private JsonNode leer(ResultActions resultado) throws Exception {
    return json.readTree(resultado.andReturn().getResponse().getContentAsString());
  }

  private Map<String, Object> solicitud(String tipo, String nombre, String periodo, Number ppa) {
    Map<String, Object> datos = SolicitudesTests.solicitud(tipo, nombre);
    datos.put("periodo", periodo);
    datos.put("fechaRecepcion", hoy().toString());
    if (ppa != null) {
      datos.put("ppa", ppa);
    }
    return datos;
  }

  private JsonNode registrar(Map<String, ?> datos) throws Exception {
    abrirTemporada((String) datos.get("tipoTramite"), (String) datos.get("periodo"));
    return leer(
        enviar(sesionDe(Perfil.SECRETARIA), "/api/solicitudes", datos)
            .andExpect(status().isCreated()));
  }

  private long id(JsonNode solicitud) {
    return solicitud.get("id").asLong();
  }

  private Map<String, Object> determinacion(String resultado, String motivo) {
    Map<String, Object> datos = new HashMap<>();
    datos.put("resultado", resultado);
    datos.put("fecha", hoy().toString());
    datos.put("autoridades", List.of("DIRECTOR", "DECANO", "VICEDECANO"));
    datos.put("motivo", motivo);
    return datos;
  }

  // ---------- requisitos (CU-10) ----------

  @Test
  void verificar_requisitos_guarda_los_cambios_con_historial_y_no_bloquea() throws Exception {
    // No se usa TRASPASO: SolicitudesTests le registra versiones de catálogo en la base compartida.
    JsonNode s = registrar(solicitud("CAMBIO_RESIDENCIA", "Estudiante ficticio", "REQ-1", 60));
    String ruta = "/api/solicitudes/" + id(s) + "/requisitos";
    long primero = s.get("requisitos").get("requisitos").get(0).get("id").asLong();
    long segundo = s.get("requisitos").get("requisitos").get(1).get("id").asLong();
    MockHttpSession secretaria = sesionDe(Perfil.SECRETARIA);

    enviar(
            secretaria,
            ruta,
            Map.of(
                "requisitos",
                List.of(
                    Map.of("requisitoId", primero, "situacion", "CUMPLE"),
                    Map.of("requisitoId", segundo, "situacion", "FALTA"))))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.verificaciones.length()").value(2))
        .andExpect(jsonPath("$.historial[1].tipo").value("REQUISITOS_REVISADOS"))
        .andExpect(jsonPath("$.historial[1].cambios.length()").value(2));
    mvc.perform(get("/api/solicitudes").param("periodo", "REQ-1").session(secretaria))
        .andExpect(jsonPath("$.elementos[0].requisitosFaltantes").value(1));

    enviar(
            secretaria,
            ruta,
            Map.of(
                "requisitos",
                List.of(
                    Map.of("requisitoId", primero, "situacion", "CUMPLE"),
                    Map.of("requisitoId", segundo, "situacion", "CUMPLE"))))
        .andExpect(status().isCreated())
        // Solo se guarda el que cambió, con su situación anterior.
        .andExpect(jsonPath("$.historial[2].cambios.length()").value(1))
        .andExpect(jsonPath("$.historial[2].cambios[0].valorAnterior").value("Falta"))
        .andExpect(jsonPath("$.historial[2].cambios[0].valorNuevo").value("Cumple"))
        .andExpect(jsonPath("$.situacion").value("RECIBIDA"));

    enviar(
            secretaria,
            ruta,
            Map.of("requisitos", List.of(Map.of("requisitoId", primero, "situacion", "CUMPLE"))))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.codigo").value("SIN_CAMBIOS"));
    // Un requisito de otro trámite no corresponde a esta solicitud.
    JsonNode otra = registrar(solicitud("EXENCION_CUP_PSA", "Otro ficticio", "REQ-1", null));
    long ajeno = otra.get("requisitos").get("requisitos").get(0).get("id").asLong();
    enviar(
            secretaria,
            ruta,
            Map.of("requisitos", List.of(Map.of("requisitoId", ajeno, "situacion", "CUMPLE"))))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.codigo").value("REQUISITO_NO_VALIDO"));
  }

  // ---------- determinación (CU-11) ----------

  @Test
  void solo_el_director_registra_la_determinacion_y_las_anteriores_se_conservan() throws Exception {
    long id = id(registrar(solicitud("CAMBIO_CARRERA", "Estudiante ficticio", "DET-1", 40)));
    String ruta = "/api/solicitudes/" + id + "/determinaciones";
    for (Perfil perfil : List.of(Perfil.COORDINACION, Perfil.SECRETARIA)) {
      enviar(sesionDe(perfil), ruta, determinacion("APROBADA", null))
          .andExpect(status().isForbidden());
    }
    MockHttpSession director = sesionDe(Perfil.DIRECTOR);
    enviar(director, ruta, determinacion("RECHAZADA", " "))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.codigo").value("MOTIVO_REQUERIDO"));
    Map<String, Object> sinAutoridad = determinacion("APROBADA", null);
    sinAutoridad.put("autoridades", List.of());
    enviar(director, ruta, sinAutoridad).andExpect(status().isBadRequest());
    Map<String, Object> futura = determinacion("APROBADA", null);
    futura.put("fecha", hoy().plusDays(1).toString());
    enviar(director, ruta, futura)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.codigo").value("FECHA_FUTURA"));
    Map<String, Object> previa = determinacion("APROBADA", null);
    previa.put("fecha", hoy().minusDays(1).toString());
    enviar(director, ruta, previa)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.codigo").value("FECHA_NO_VALIDA"));

    enviar(director, ruta, determinacion("RECHAZADA", "Motivo ficticio"))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.situacion").value("RECHAZADA"));
    // El PPA bajo no impide aprobar: decide la autoridad.
    enviar(director, ruta, determinacion("APROBADA", null))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.situacion").value("APROBADA"))
        .andExpect(jsonPath("$.determinaciones.length()").value(2))
        .andExpect(jsonPath("$.determinaciones[0].resultado").value("APROBADA"))
        .andExpect(jsonPath("$.determinaciones[0].autoridades.length()").value(3))
        .andExpect(jsonPath("$.determinaciones[1].motivo").value("Motivo ficticio"));

    // Lo que responde otra unidad queda en el historial; no cambia lo resuelto.
    enviar(
            director,
            "/api/solicitudes/" + id + "/respuestas-externas",
            Map.of(
                "unidadOrigen", "Unidad ficticia",
                "fechaRespuesta", hoy().toString(),
                "resultadoComunicado", "Rechazado"))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.situacion").value("APROBADA"))
        .andExpect(jsonPath("$.determinaciones[0].resultado").value("APROBADA"));
    assertThat(auditoriaDeEntidad("SOLICITUD_DETERMINACION_REGISTRADA", "solicitud", id))
        .hasSize(2);
    assertThat(bitacoraCompleta()).doesNotContain("Motivo ficticio");
  }

  // ---------- corrección y anulación ----------

  private Map<String, Object> correccion(JsonNode s, String nombre) {
    Map<String, Object> datos = new HashMap<>();
    datos.put("version", s.get("version").asInt());
    datos.put("motivo", "Error de registro ficticio");
    datos.put("estudianteNombre", nombre);
    datos.put("estudianteRegistro", "000-FICTICIO");
    datos.put("periodo", s.get("periodo").asString());
    datos.put("fechaRecepcion", s.get("fechaRecepcion").asString());
    datos.put("descripcion", "Solicitud ficticia de prueba");
    return datos;
  }

  @Test
  void corregir_guarda_los_valores_anteriores_y_detecta_cambios_ajenos() throws Exception {
    String nombre = nombreUnico("Nombre anterior");
    Map<String, Object> alta = solicitud("CASO_ESPECIAL_ACADEMICO", nombre, "COR-1", null);
    alta.put("materias", List.of(Map.of("materia", "MAT-1", "grupo", "SA")));
    JsonNode s = registrar(alta);
    MockHttpSession secretaria = sesionDe(Perfil.SECRETARIA);
    String ruta = "/api/solicitudes/" + id(s) + "/correcciones";
    Map<String, Object> datos = correccion(s, "Nombre corregido");
    datos.put(
        "materias", List.of(Map.of("materia", "MAT-1"), Map.of("materia", "MAT-2", "grupo", "SB")));

    enviar(secretaria, ruta, datos)
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.estudianteNombre").value("Nombre corregido"))
        .andExpect(jsonPath("$.materias.length()").value(2))
        .andExpect(jsonPath("$.limiteMaterias.materiasSolicitadas").value(2))
        .andExpect(jsonPath("$.version").value(2))
        .andExpect(jsonPath("$.historial[1].tipo").value("CORRECCION"))
        .andExpect(jsonPath("$.historial[1].cambios.length()").value(2))
        .andExpect(jsonPath("$.historial[1].cambios[0].valorAnterior").value(nombre))
        .andExpect(jsonPath("$.historial[1].cambios[1].valorAnterior").value("MAT-1 (SA)"));
    enviar(secretaria, ruta, datos)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.codigo").value("VERSION_DESACTUALIZADA"));
    datos.put("version", 2);
    enviar(secretaria, ruta, datos)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.codigo").value("SIN_CAMBIOS"));
    assertThat(auditoriaDeEntidad("SOLICITUD_CORREGIDA", "solicitud", id(s))).hasSize(1);
    assertThat(bitacoraCompleta()).doesNotContain(nombre);
  }

  @Test
  void corregir_el_periodo_o_la_fecha_respeta_las_temporadas() throws Exception {
    JsonNode s = registrar(solicitud("TRASPASO", "Estudiante ficticio", "COR-3", 60));
    String ruta = "/api/solicitudes/" + id(s) + "/correcciones";
    MockHttpSession secretaria = sesionDe(Perfil.SECRETARIA);
    Map<String, Object> datos = correccion(s, "Estudiante ficticio");
    datos.put("ppa", 60);
    datos.put("periodo", "SIN-TEMPORADA");
    enviar(secretaria, ruta, datos)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.codigo").value("SIN_TEMPORADA"));
    datos.put("periodo", "COR-3");
    datos.put("fechaRecepcion", "1999-12-31");
    enviar(secretaria, ruta, datos)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.codigo").value("FECHA_FUERA_DE_TEMPORADA"));
  }

  // ---------- revisión y cierre ----------

  @Test
  void una_solicitud_pasa_a_revision_se_resuelve_y_se_finaliza() throws Exception {
    long id = id(registrar(solicitud("TRASPASO", "Estudiante ficticio", "FLU-1", 70)));
    String ruta = "/api/solicitudes/" + id;
    MockHttpSession coordinacion = sesionDe(Perfil.COORDINACION);
    enviar(sesionDe(Perfil.SECRETARIA), ruta + "/revision", Map.of())
        .andExpect(status().isForbidden());
    enviar(sesionDe(Perfil.SECRETARIA), ruta + "/finalizacion", Map.of())
        .andExpect(status().isForbidden());
    enviar(coordinacion, ruta + "/finalizacion", Map.of())
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.codigo").value("SITUACION_NO_VALIDA"));

    enviar(coordinacion, ruta + "/revision", Map.of())
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.situacion").value("EN_REVISION"));
    enviar(coordinacion, ruta + "/revision", Map.of())
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.codigo").value("SITUACION_NO_VALIDA"));

    // Observada: se subsana y vuelve a revisión.
    MockHttpSession director = sesionDe(Perfil.DIRECTOR);
    enviar(director, ruta + "/determinaciones", determinacion("OBSERVADA", "Falta un papel"))
        .andExpect(jsonPath("$.situacion").value("OBSERVADA"));
    enviar(coordinacion, ruta + "/revision", Map.of())
        .andExpect(jsonPath("$.situacion").value("EN_REVISION"));
    enviar(director, ruta + "/determinaciones", determinacion("APROBADA", null))
        .andExpect(jsonPath("$.situacion").value("APROBADA"));
    enviar(coordinacion, ruta + "/finalizacion", Map.of("descripcion", "Cierre ficticio"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.situacion").value("FINALIZADA"))
        .andExpect(jsonPath("$.determinaciones[0].resultado").value("APROBADA"));
    assertThat(auditoriaDeEntidad("SOLICITUD_EN_REVISION", "solicitud", id)).hasSize(2);
    assertThat(auditoriaDeEntidad("SOLICITUD_FINALIZADA", "solicitud", id)).hasSize(1);
  }

  @Test
  void solo_el_director_anula_y_la_solicitud_queda_de_solo_lectura() throws Exception {
    JsonNode s = registrar(solicitud("TRASPASO", "Estudiante ficticio", "ANU-1", 70));
    String ruta = "/api/solicitudes/" + id(s);
    Map<String, Object> anulacion = Map.of("version", 1, "motivo", "Duplicada (ficticio)");
    for (Perfil perfil : List.of(Perfil.COORDINACION, Perfil.SECRETARIA)) {
      enviar(sesionDe(perfil), ruta + "/anulacion", anulacion).andExpect(status().isForbidden());
    }
    MockHttpSession director = sesionDe(Perfil.DIRECTOR);
    enviar(director, ruta + "/anulacion", anulacion)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.situacion").value("ANULADA"))
        .andExpect(jsonPath("$.anulacion.motivo").value("Duplicada (ficticio)"));

    enviar(director, ruta + "/anulacion", Map.of("version", 2, "motivo", "Otra vez"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.codigo").value("SOLICITUD_ANULADA"));
    enviar(director, ruta + "/actuaciones", Map.of("tipo", "ACTUACION", "descripcion", "x"))
        .andExpect(status().isConflict());
    enviar(director, ruta + "/determinaciones", determinacion("APROBADA", null))
        .andExpect(status().isConflict());
    Map<String, Object> datos = correccion(s, "Otro nombre");
    datos.put("version", 2);
    enviar(director, ruta + "/correcciones", datos).andExpect(status().isConflict());
    mvc.perform(
            get("/api/solicitudes")
                .param("periodo", "ANU-1")
                .param("situacion", "ANULADA")
                .session(director))
        .andExpect(jsonPath("$.total").value(1));
  }
}
