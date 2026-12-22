package com.act.geomapper.presentation.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.act.geomapper.domain.models.Proyecto
import com.act.geomapper.ui.theme.GlassBox
import java.text.SimpleDateFormat
import java.util.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NuevoProyectoSheet(
    onDismiss: () -> Unit,
    onCrear: (nombre: String, descripcion: String) -> Unit
) {
    var nombre      by remember { mutableStateOf("") }
    var descripcion by remember { mutableStateOf("") }
    val s = com.act.geomapper.ui.theme.LocalStrings.current

    ModalBottomSheet(
        onDismissRequest  = onDismiss,
        containerColor    = Color(0xFF111111),
        dragHandle        = { BottomSheetDefaults.DragHandle(color = Color.White.copy(0.3f)) }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(s.nuevoProyecto, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)

            OutlinedTextField(
                value         = nombre,
                onValueChange = { nombre = it },
                label         = { Text(s.nombreProyectoLabel) },
                singleLine    = true,
                modifier      = Modifier.fillMaxWidth(),
                colors        = sheetTextFieldColors()
            )
            OutlinedTextField(
                value         = descripcion,
                onValueChange = { descripcion = it },
                label         = { Text(s.descripcionOpcional) },
                maxLines      = 3,
                modifier      = Modifier.fillMaxWidth(),
                colors        = sheetTextFieldColors()
            )

            Row(
                modifier              = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    colors  = ButtonDefaults.outlinedButtonColors(contentColor = Color.White.copy(0.7f)),
                    border  = ButtonDefaults.outlinedButtonBorder.copy(width = 1.dp)
                ) { Text(s.cancelar) }

                Button(
                    onClick  = { onCrear(nombre, descripcion); onDismiss() },
                    enabled  = nombre.isNotBlank(),
                    colors   = ButtonDefaults.buttonColors(containerColor = Color(0xFF1B5E20))
                ) { Text(s.crearProyecto) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ListaProyectosSheet(
    proyectos: List<Proyecto>,
    proyectoActivoId: Long?,
    onSeleccionar: (Long) -> Unit,
    onEliminar: (Long) -> Unit,
    onExportar: (Proyecto) -> Unit,
    onNuevo: () -> Unit,
    onDismiss: () -> Unit
) {
    val s = com.act.geomapper.ui.theme.LocalStrings.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor   = Color(0xFF111111),
        dragHandle       = { BottomSheetDefaults.DragHandle(color = Color.White.copy(0.3f)) }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(s.proyectos, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = onNuevo, colors = ButtonDefaults.textButtonColors(contentColor = Color(0xFF81C784))) {
                    Icon(Icons.Default.Add, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(s.nuevo, fontSize = 13.sp)
                }
            }

            if (proyectos.isEmpty()) {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    Text(s.sinProyectos, color = Color.White.copy(0.5f), fontSize = 13.sp)
                }
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(proyectos, key = { it.id }) { proy ->
                        val activo = proy.id == proyectoActivoId
                        GlassBox(shape = RoundedCornerShape(14.dp)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSeleccionar(proy.id); onDismiss() }
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    if (activo) Icons.Default.FolderOpen else Icons.Default.Folder,
                                    null,
                                    tint     = if (activo) Color(0xFF81C784) else Color.White.copy(0.5f),
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text("${proy.nombre} · #${proy.id}", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                    Text(
                                        "%.2f ha · %s".format(
                                            proy.totalArea,
                                            if (proy.fechaCreacion > 0) SimpleDateFormat("dd/MM/yy", Locale.getDefault()).format(Date(proy.fechaCreacion * 1000)) else "—"
                                        ),
                                        color = Color.White.copy(0.5f), fontSize = 11.sp
                                    )
                                }
                                if (activo) {
                                    Icon(Icons.Default.CheckCircle, null, tint = Color(0xFF4CAF50), modifier = Modifier.size(18.dp))
                                }
                                IconButton(onClick = { onExportar(proy); onDismiss() }, modifier = Modifier.size(28.dp)) {
                                    Icon(Icons.Default.Share, null, tint = Color(0xFF00838F), modifier = Modifier.size(16.dp))
                                }
                                if (proy.id != 1L) IconButton(onClick = { onEliminar(proy.id) }, modifier = Modifier.size(28.dp)) {
                                    Icon(Icons.Default.Delete, null, tint = Color(0xFFEF5350), modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun sheetTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor     = Color.White,
    unfocusedTextColor   = Color.White.copy(0.8f),
    focusedBorderColor   = Color(0xFF2E7D32),
    unfocusedBorderColor = Color.White.copy(0.3f),
    focusedLabelColor    = Color(0xFF81C784),
    unfocusedLabelColor  = Color.White.copy(0.5f),
    cursorColor          = Color.White
)

@Composable
fun DestinoProyectoDialog(
    titulo: String, proyectos: List<Proyecto>, activo: Long?, ocupado: Boolean,
    onCancelar: () -> Unit, onConfirmar: (Proyecto) -> Unit
) {
    var destino by remember { mutableStateOf(activo) }
    val elegido = proyectos.firstOrNull { it.id == destino }
    AlertDialog(
        onDismissRequest = {},
        title = { Text(titulo) },
        text = {
            Column {
                Text("Proyecto de destino")
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(proyectos, key = { it.id }) { p ->
                        Row(Modifier.fillMaxWidth().clickable(enabled = !ocupado) { destino = p.id }
                            .padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = destino == p.id, onClick = null, enabled = !ocupado)
                            Spacer(Modifier.width(8.dp))
                            Text("${p.nombre} · #${p.id}" + if (p.id == activo) " (activo)" else "")
                        }
                    }
                }
                if (proyectos.isEmpty()) Text("Crea otro proyecto antes de mover la entidad.")
                if (ocupado) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            Button(enabled = elegido != null && !ocupado, onClick = { elegido?.let(onConfirmar) }) {
                Text("Confirmar")
            }
        },
        dismissButton = { TextButton(enabled = !ocupado, onClick = onCancelar) { Text("Cancelar") } }
    )
}
