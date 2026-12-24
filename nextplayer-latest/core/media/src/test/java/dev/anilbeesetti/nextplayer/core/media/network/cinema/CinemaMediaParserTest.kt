package dev.anilbeesetti.nextplayer.core.media.network.cinema

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CinemaMediaParserTest {

    @Test
    fun `parses 4K UHD Dolby Vision Atmos Hybrid Remux accurately`() {
        val filename =
            "The.Avengers.2012.UHD.BluRay.2160p.TrueHD.Atmos.7.1.DV.HEVC.HYBRID.REMUX-FraMeSToR.mkv"
        val meta = CinemaMediaParser.parse(filename)

        assertEquals(
            "The Avengers",
            meta.title,
        )
        assertEquals(
            2012,
            meta.year,
        )
        assertFalse(meta.isSeries)
        assertEquals(
            "4K",
            meta.resolution,
        )
        assertEquals(
            "uhd_bluray",
            meta.discLogo,
        )
        assertTrue(meta.isRemux)
        assertEquals(
            "REMUX",
            meta.source,
        )
        assertTrue(meta.hasDV)
        assertTrue(meta.hasHDR)
        assertEquals(
            "dolby_atmos",
            meta.audioLogo,
        )
        assertEquals(
            "TrueHD",
            meta.audioSub,
        )
        assertEquals(
            "7.1",
            meta.audioChannels,
        )
        assertTrue(meta.hasObjectAudio)
        assertEquals(
            "HEVC",
            meta.codec,
        )
        assertEquals(
            listOf("Hybrid"),
            meta.editions,
        )
        assertEquals(
            "FraMeSToR",
            meta.group,
        )
        assertEquals(
            12,
            meta.posterKey.length,
        )
    }

    @Test
    fun `parses 1080p Blu-ray Remux with DTS-HD MA 7_1`() {
        val filename =
            "Hai.Phuong.2019.1080p.Blu-ray.Remux.AVC.DTS-HD.MA.7.1-KRaLiMaRKo.mkv"
        val meta = CinemaMediaParser.parse(filename)

        assertEquals(
            "Hai Phuong",
            meta.title,
        )
        assertEquals(
            2019,
            meta.year,
        )
        assertEquals(
            "1080p",
            meta.resolution,
        )
        assertEquals(
            "bluray",
            meta.discLogo,
        )
        assertTrue(meta.isRemux)
        assertEquals(
            "dts_hd_ma",
            meta.audioLogo,
        )
        assertEquals(
            "7.1",
            meta.audioChannels,
        )
        assertEquals(
            "AVC",
            meta.codec,
        )
        assertEquals(
            "KRaLiMaRKo",
            meta.group,
        )
    }

    @Test
    fun `parses TV episodes individually while sharing the same show posterKey`() {
        val ep1 = CinemaMediaParser.parse(
            "Stranger.Things.S01E01.Chapter.One.The.Vanishing.of.Will.Byers." +
                "UHD.BluRay.2160p.DTS-HD.MA.5.1.DV.HEVC.REMUX-FraMeSToR.mkv",
        )
        val ep2 = CinemaMediaParser.parse(
            "Stranger.Things.S01E02.Chapter.Two.The.Weirdo.on.Maple.Street." +
                "UHD.BluRay.2160p.DTS-HD.MA.5.1.DV.HEVC.REMUX-FraMeSToR.mkv",
        )

        assertTrue(ep1.isSeries)
        assertEquals(
            "Stranger Things",
            ep1.seriesName,
        )
        assertEquals(
            "S01E01",
            ep1.episodeCode,
        )
        assertEquals(
            "Chapter One The Vanishing of Will Byers",
            ep1.episodeTitle,
        )
        assertEquals(
            "S01E02",
            ep2.episodeCode,
        )
        assertEquals(
            "Chapter Two The Weirdo on Maple Street",
            ep2.episodeTitle,
        )
        assertEquals(
            ep1.posterKey,
            ep2.posterKey,
        )
    }

    @Test
    fun `parses WEB-DL HDR10+ DD+ Atmos and FLAC 1_0 releases`() {
        val webdl = CinemaMediaParser.parse(
            "Dune.Part.Two.2024.2160p.WEB-DL.HDR10+.DDP5.1.Atmos.H.265-FLUX.mkv",
        )
        assertEquals(
            "Dune Part Two",
            webdl.title,
        )
        assertEquals(
            "WEB-DL",
            webdl.source,
        )
        assertEquals(
            "",
            webdl.discLogo,
        )
        assertTrue(webdl.hasHDR10P)
        assertEquals(
            "dolby_atmos",
            webdl.audioLogo,
        )
        assertEquals(
            "DD+",
            webdl.audioSub,
        )
        assertEquals(
            "5.1",
            webdl.audioChannels,
        )
        assertEquals(
            "FLUX",
            webdl.group,
        )

        val flac = CinemaMediaParser.parse(
            "The.Shining.1980.REPACK.2160p.UHD.Blu-ray.Remux.DV.HDR.HEVC.FLAC.1.0-CiNEPHiLES.mkv",
        )
        assertEquals(
            "The Shining",
            flac.title,
        )
        assertEquals(
            "flac_trans",
            flac.audioLogo,
        )
        assertEquals(
            "1.0",
            flac.audioChannels,
        )
        assertTrue(flac.hasDV)
        assertTrue("HDR10" in flac.hdr)
    }

    @Test
    fun `preserves abbreviations and extracts TMDB query candidates`() {
        val dr = CinemaMediaParser.parse("Dr.Strangelove.1964.2160p.UHD.BluRay.REMUX.mkv")
        assertEquals(
            "Dr. Strangelove",
            dr.title,
        )

        val aka = CinemaMediaParser.parse(
            "In.the.Mood.for.Love.aka.Fa.yeung.nin.wa.2000.2160p.Criterion.Collection.REMUX.mkv",
        )
        assertEquals(
            listOf(
                "Fa yeung nin wa",
                "In the Mood for Love",
            ),
            CinemaMediaParser.tmdbQueryCandidates(aka.title),
        )
        assertEquals(
            listOf("Criterion"),
            aka.editions,
        )

        val plain = CinemaMediaParser.parse("HomeVideo.mp4")
        assertEquals(
            "HomeVideo",
            plain.title,
        )
        assertNull(plain.year)
        assertEquals(
            "",
            plain.group,
        )
    }

    @Test
    fun `masks TMDB API keys safely`() {
        assertEquals(
            "",
            maskTmdbApiKey("   "),
        )
        assertEquals(
            "****",
            maskTmdbApiKey("1234"),
        )
        assertEquals(
            "abcd...wxyz",
            maskTmdbApiKey("abcdef1234567890wxyz"),
        )
    }
}
