package com.act.geomapper.data.database

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface ProyectoDao {
    @Query("""
        SELECT p.id, p.nombre, p.descripcion, p.fechaCreacion,
               COALESCE(SUM(e.area), 0.0) AS totalArea,
               p.municipio, p.departamento
        FROM proyectos AS p
        LEFT JOIN predios AS e ON e.proyectoId = p.id
        GROUP BY p.id, p.nombre, p.descripcion, p.fechaCreacion,
                 p.municipio, p.departamento
        ORDER BY p.fechaCreacion DESC, p.id DESC
    """)
    fun observarTodos(): Flow<List<ProyectoEntity>>

    @Query("SELECT * FROM proyectos WHERE id = :id")
    suspend fun obtenerPorId(id: Long): ProyectoEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertar(proyecto: ProyectoEntity): Long

    @Update
    suspend fun actualizar(proyecto: ProyectoEntity)

    @Delete
    suspend fun eliminar(proyecto: ProyectoEntity)

    @Query("UPDATE proyectos SET totalArea = :area WHERE id = :id")
    suspend fun actualizarArea(id: Long, area: Double)
}

@Dao
interface PredioDao {
    @Query("UPDATE predios SET proyectoId = :destino WHERE id = :id AND proyectoId = :origen")
    suspend fun mover(id: Long, origen: Long, destino: Long): Int

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertarLote(entidades: List<PredioEntity>)

    @Transaction
    suspend fun reemplazarPoligono(id: Long, proyecto: Long, wkt: String, partes: List<PredioEntity>) {
        val base = obtenerPorId(id)
        check(base != null && base.proyectoId == proyecto && base.geometryWKT == wkt) {
            "El polígono cambió o ya fue dividido. Vuelve a seleccionarlo."
        }
        require(partes.size >= 2 && partes.all { it.id == 0L && it.proyectoId == proyecto })
        insertarLote(partes)
        eliminar(base)
    }

    @Query("SELECT * FROM predios WHERE proyectoId = :proyectoId ORDER BY fechaCaptura DESC")
    fun observarPorProyecto(proyectoId: Long): Flow<List<PredioEntity>>

    // Todos los predios de todos los proyectos — para Capas sin importar proyecto activo
    @Query("SELECT * FROM predios ORDER BY fechaCaptura DESC")
    fun observarTodos(): Flow<List<PredioEntity>>

    @Query("SELECT * FROM predios WHERE id = :id")
    suspend fun obtenerPorId(id: Long): PredioEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertar(predio: PredioEntity): Long

    @Update
    suspend fun actualizar(predio: PredioEntity)

    @Delete
    suspend fun eliminar(predio: PredioEntity)

    @Query("DELETE FROM predios WHERE proyectoId = :proyectoId")
    suspend fun eliminarPorProyecto(proyectoId: Long)
}

@Dao
interface SyncQueueDao {
    @Query("SELECT * FROM sync_queue ORDER BY fechaCreacion ASC")
    suspend fun obtenerPendientes(): List<SyncQueueEntity>

    @Insert
    suspend fun encolar(item: SyncQueueEntity): Long

    @Delete
    suspend fun eliminar(item: SyncQueueEntity)

    @Query("UPDATE sync_queue SET intentos = intentos + 1 WHERE id = :id")
    suspend fun incrementarIntentos(id: Long)
}
