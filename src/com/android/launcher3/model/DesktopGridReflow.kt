/*
 * Copyright (C) 2026 The LineageOS Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.launcher3.model

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import com.android.launcher3.LauncherSettings.Favorites
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.provider.LauncherDbUtils.asSequence
import com.android.launcher3.util.GridOccupancy

/**
 * Fits the desktop items of a PC into a new grid of [columns] by [rows] (#223). An item keeps its
 * page and its cell when it still fits there, so a tidy column or row of icons stays as it was. The
 * rest take the first free cells in reading order, from their own page on, and new pages when the
 * pages are full: the order of "Arrange by name" and of the stock grid migration. A widget wider or
 * taller than the grid is cut to it.
 *
 * [fixedItems] are items that the model adds outside the database; their cells are kept free.
 */
internal class DesktopGridReflow(
    private val columns: Int,
    private val rows: Int,
    private val fixedItems: Collection<ItemInfo> = emptyList(),
) {

    private class Item(
        val id: Int,
        val screenId: Int,
        val cellX: Int,
        val cellY: Int,
        val spanX: Int,
        val spanY: Int,
    )

    private val pages = HashMap<Int, GridOccupancy>()

    /** Moves the items of the desktop in [table] of [db]; returns how many moved. */
    fun apply(db: SQLiteDatabase, table: String): Int {
        val items = readDesktopItems(db, table)
        val (kept, moved) = items.partition(::fits)
        kept.forEach { page(it.screenId).markCells(it.cellX, it.cellY, it.spanX, it.spanY, true) }
        var nextNewScreenId = (items.maxOfOrNull { it.screenId } ?: 0) + 1
        moved
            .sortedWith(compareBy<Item>({ it.screenId }, { it.cellY }, { it.cellX }))
            .forEach { item ->
                val spanX = minOf(item.spanX, columns)
                val spanY = minOf(item.spanY, rows)
                val cell = IntArray(2)
                val screenId =
                    pagesFrom(item.screenId).firstOrNull {
                        page(it).findVacantCell(cell, spanX, spanY)
                    } ?: nextNewScreenId++.also { page(it).findVacantCell(cell, spanX, spanY) }
                page(screenId).markCells(cell[0], cell[1], spanX, spanY, true)
                db.update(
                    table,
                    ContentValues().apply {
                        put(Favorites.SCREEN, screenId)
                        put(Favorites.CELLX, cell[0])
                        put(Favorites.CELLY, cell[1])
                        put(Favorites.SPANX, spanX)
                        put(Favorites.SPANY, spanY)
                    },
                    "${Favorites._ID} = ?",
                    arrayOf(item.id.toString()),
                )
            }
        return moved.size
    }

    private fun fits(item: Item) =
        item.cellX >= 0 &&
            item.cellY >= 0 &&
            item.cellX + item.spanX <= columns &&
            item.cellY + item.spanY <= rows

    /** The page [screenId] and the existing pages after it, in order. */
    private fun pagesFrom(screenId: Int) =
        (pages.keys.filter { it > screenId }.sorted()).let { listOf(screenId) + it }

    private fun page(screenId: Int) =
        pages.getOrPut(screenId) {
            GridOccupancy(columns, rows).apply {
                fixedItems
                    .filter { it.container == Favorites.CONTAINER_DESKTOP }
                    .filter { it.screenId == screenId }
                    .forEach { markCells(it, true) }
            }
        }

    private fun readDesktopItems(db: SQLiteDatabase, table: String): List<Item> =
        db.query(
                table,
                arrayOf(
                    Favorites._ID,
                    Favorites.SCREEN,
                    Favorites.CELLX,
                    Favorites.CELLY,
                    Favorites.SPANX,
                    Favorites.SPANY,
                ),
                "${Favorites.CONTAINER} = ${Favorites.CONTAINER_DESKTOP}",
                null,
                null,
                null,
                null,
            )
            .use { c ->
                c.asSequence()
                    .map {
                        Item(
                            id = it.getInt(0),
                            screenId = it.getInt(1),
                            cellX = it.getInt(2),
                            cellY = it.getInt(3),
                            spanX = maxOf(1, it.getInt(4)),
                            spanY = maxOf(1, it.getInt(5)),
                        )
                    }
                    .toList()
            }
}
