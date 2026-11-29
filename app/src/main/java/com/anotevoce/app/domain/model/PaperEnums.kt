package com.anotevoce.app.domain.model

import androidx.compose.ui.graphics.Color

enum class PaperTone(val id: String, val displayName: String, val accentColor: Color) {
    ELEGANCE_NOIR("ELEGANCE_NOIR", "Élégance Noir", Color(0xFFC9A96E)),
    MINIMALIST_PRO("MINIMALIST_PRO", "Minimalist Pro", Color(0xFF888888)),
    TROPICAL_VIBES("TROPICAL_VIBES", "Tropical Vibes", Color(0xFFE07B39)),
    TECH_DARK("TECH_DARK", "Tech Dark", Color(0xFF00D2FF)),
    ARCTIC_FRESH("ARCTIC_FRESH", "Arctic Fresh", Color(0xFF7EC8E3)),
    BOTANICO_FLORAL("BOTANICO_FLORAL", "Jardim Floral", Color(0xFF9A9A98)),
    LUA_NUVENS("LUA_NUVENS", "Lua & Nuvens", Color(0xFF8FB1D4)),
    SALVIA_BOTANICA("SALVIA_BOTANICA", "Sálvia", Color(0xFF7E937D)),
    AREIA_TERRACOTA("AREIA_TERRACOTA", "Terracota", Color(0xFFD79E7E));

    companion object {
        fun fromId(id: String): PaperTone = entries.find { it.id == id } ?: MINIMALIST_PRO
    }
}

enum class PaperPattern(val id: String, val displayName: String) {
    LINHAS("LINHAS", "Linhas"),
    SEM_LINHAS("SEM_LINHAS", "Sem linhas"),
    PONTILHADO("PONTILHADO", "Pontilhado");

    companion object {
        fun fromId(id: String): PaperPattern = entries.find { it.id == id } ?: LINHAS
    }
}

enum class FontSize(val id: String, val label: String, val badge: String, val spSize: Float, val lineStepDp: Float) {
    NORMAL("normal", "A", "", 15f, 28f),
    MEDIO("medio", "A", "+", 19f, 34f),
    GRANDE("grande", "A", "++", 24f, 40f);

    companion object {
        fun fromId(id: String): FontSize = entries.find { it.id == id } ?: NORMAL
        fun next(current: FontSize): FontSize = when (current) {
            NORMAL -> MEDIO
            MEDIO -> GRANDE
            GRANDE -> NORMAL
        }
    }
}
