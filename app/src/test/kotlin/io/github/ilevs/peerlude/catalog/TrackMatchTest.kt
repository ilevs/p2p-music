package io.github.ilevs.peerlude.catalog

import io.github.ilevs.peerlude.playback.AudioFile
import io.github.ilevs.peerlude.playback.OpenedAlbum
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

// File paths as the 2026-11-28 probe found them in real releases (probe/singles_probe.py).
class TrackMatchTest {
    @Test
    fun findsASingleInADiscographyFolder() {
        val files =
            files(
                "БИ-2/1) Альбомы/2017 - Горизонт событий/01. Лайки.flac",
                "$SINGLES/27.1) 2025 - Танцуй (feat. Л. Вайкуле) [M2™]/01. Танцуй (feat. Л. Вайкуле).flac",
                "$SINGLES/27.1) 2025 - Танцуй (feat. Л. Вайкуле) [M2™]/cover.jpg",
            )
        assertEquals(files[1], matchTrack("Би-2", "Танцуй", "БИ-2 - Дискография", files)?.file)
    }

    @Test
    fun readsNumbersAndArtistPrefixesInFileNames() {
        assertEquals("Derezzed", fileTitle("Daft Punk/2010 - Tron Legacy/13.-Derezzed.flac", "Daft Punk"))
        assertEquals("Не Вдвоем", fileTitle("2024 - Белая полоса/08. Молчат Дома - Не Вдвоем.flac", "Molchat Doma"))
        assertEquals("1979", fileTitle("1979.mp3", "The Smashing Pumpkins"))
        assertEquals("Monica (Demo)", fileTitle("2025 - Reflections/03 Monica (Demo).flac", "Imagine Dragons"))
        assertEquals("Phoneglow", fileTitle("CD2 - 01 - Phoneglow.mp3", "Burial"))
        assertEquals("Ростов", fileTitle("Баста/39. Ростов.mp3", "Баста"))
    }

    @Test
    fun readsBracketsWrittenWithout() {
        val files = files("Pink Floyd - The Dark Side Of The Moon (1973) [MP3 320]/02. Breathe In The Air.mp3")
        assertEquals(files[0], matchTrack("Pink Floyd", "Breathe (In the Air)", "Pink Floyd - DSOTM", files)?.file)
    }

    @Test
    fun matchesAcrossAlphabets() {
        assertEquals(titleKey("Ty Zhe Ne Znaesh"), titleKey("Ты же не знаешь"))
        assertEquals(titleKey("Ne Vdvoem"), titleKey("Не вдвоём"))
        val files = files("Молчат Дома - Дискография (FLAC)/2018 - Этажи/05. Молчат Дома - Ты же не знаешь.flac")
        assertEquals(files[0], matchTrack("Molchat Doma", "Ty Zhe Ne Znaesh", "Discography", files)?.file)
    }

    @Test
    fun keepsVersionsApart() {
        val files =
            files(
                "Молчат Дома/2024 - Белая полоса/08. Молчат Дома - Не Вдвоем.flac",
                "Кино/1990 - Атаман/Кино - Атаман [Инструментальная версия 2012].flac",
            )
        // The probe took the original for a remix and an instrumental for the song: both wrong.
        assertNull(matchTrack("Molchat Doma", "Ne Vdvoem (Marie Vaunt Remix)", "Молчат Дома", files))
        assertNull(matchTrack("Кино", "Атаман", "Кино - Каталог", files))
        assertNull(matchTrack("Земфира", "Крым (гитарная версия)", "Земфира", files("Земфира/2022/11 - крым.mp3")))
    }

    @Test
    fun takesTheSingleEditForTheAlbumTrack() {
        val files = files("The Weeknd - MP3 Дискография/2025 - Hurry Up Tomorrow/01 - Wake Me Up.mp3")
        assertEquals(TrackMatch(files[0]), matchTrack("The Weeknd", "Wake Me Up (Single Version)", "", files))
    }

    @Test
    fun offersALiveTakeWithItsLabelOnlyWithoutTheOriginal() {
        val live = files("Сплин/2010 - Live/07. Сплин - Выхода нет (Live).mp3")
        assertEquals(TrackMatch(live[0], "live"), matchTrack("Сплин", "Выхода нет", "Сплин", live))
        val both = live + files("Сплин/2001 - 25-й кадр/03. Выхода нет.mp3")
        assertEquals(TrackMatch(both[1]), matchTrack("Сплин", "Выхода нет", "Сплин", both))
    }

    @Test
    fun servesAStoreRemasterWithTheOriginalFile() {
        val files = files("Pink Floyd/1973 - The Dark Side of the Moon/03. Time.flac")
        assertEquals(TrackMatch(files[0]), matchTrack("Pink Floyd", "Time (2023 Remaster)", "Pink Floyd", files))
    }

    @Test
    fun listsTheCatalogsTracksInItsOrderThenTheRestOfTheRelease() {
        val album = Album("deezer:1", "25-й кадр", "Сплин", "")
        val opened =
            OpenedAlbum(
                "hash",
                "Сплин - 25-й кадр",
                files("25-й кадр/01. Мое сердце.mp3", "25-й кадр/02. Бонус.mp3", "25-й кадр/03. Выхода нет (Live).mp3"),
            )
        val shown = withTracks(album, listOf("Выхода нет", "Моё сердце", "Нет такого"), opened).files
        assertEquals(listOf(2, 0, 1), shown.map { it.index })
        assertEquals(listOf("Выхода нет · live", "Моё сердце", "02. Бонус"), shown.map { it.title })
    }

    @Test
    fun wantsTheArtistInThePathOrTheReleaseName() {
        assertNull(matchTrack("Баста", "Ростов", "VA - Хиты", files("VA - Хиты/12. Ночные снайперы - Ростов.mp3")))
        val files = files("Сборник/39. Ростов.mp3")
        assertEquals(files[0], matchTrack("Баста", "Ростов", "Баста - Сборник", files)?.file)
    }

    private companion object {
        const val SINGLES = "БИ-2/3) Синглы, макси-синглы, EP`s"
    }

    private fun files(vararg paths: String) = paths.mapIndexed { i, path -> AudioFile(i, path, 1L) }
}
