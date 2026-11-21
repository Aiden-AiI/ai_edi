package com.yt.ai.infrastructure.inventory846;

import static org.junit.jupiter.api.Assertions.*;

import com.yt.ai.domain.inventory846.service.*;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.infrastructure.translation.StaediTranslationService;
import com.yt.ai.types.enums.EdiEnum;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.LocalDate;
import java.util.*;

class Inventory846StreamingTest {
    @TempDir Path directory;
    static final String HEADER =
            "aces_part_name,description,stock_qty,Atlanta,California,Illinois,New"
                + " Jersey,price,Retail Price\r\n";

    static StaediTranslationService translation() {
        return new StaediTranslationService((partner, direction, type) -> 1L);
    }

    static PartnerEntity partner() {
        var p = new PartnerEntity();
        p.setPartnerCode("TEST");
        p.setSelfIsaQualifier("ZZ");
        p.setSelfIsaId("PremiumPartsYT");
        p.setIsaQualifier("12");
        p.setIsaId("4247021455");
        p.setUsageIndicator("P");
        return p;
    }

    Path convert(Path csv, long expected) throws Exception {
        var profile = Inventory846Profile.sample();
        Path xml = directory.resolve("flat.xml"),
                model = directory.resolve("model.xml"),
                x12 = directory.resolve("result.x12");
        try (var in = new BufferedInputStream(Files.newInputStream(csv));
                var out = new BufferedOutputStream(Files.newOutputStream(xml))) {
            assertEquals(expected, Inventory846Converter.csvToXml(in, out, profile));
        }
        try (var in = new BufferedInputStream(Files.newInputStream(xml));
                var out = new BufferedOutputStream(Files.newOutputStream(model))) {
            assertEquals(
                    expected,
                    Inventory846Converter.mapToBusinessXml(
                            in,
                            out,
                            profile,
                            "All-EDI846_20261006_180632",
                            LocalDate.of(2026, 10, 6)));
        }
        var codec = translation();
        var env = codec.wrapOutbound(partner(), EdiEnum.DocType.INVENTORY_846, List.of());
        try (var in = new BufferedInputStream(Files.newInputStream(model));
                var out = new BufferedOutputStream(Files.newOutputStream(x12))) {
            codec.writeBusinessXml(env, in, out);
        }
        try (var in = new BufferedInputStream(Files.newInputStream(x12))) {
            assertTrue(codec.validate(in).isEmpty());
        }
        return x12;
    }

    @Test
    void quotedCsvAndWarehouseFlagsMapToActualSegments() throws Exception {
        Path csv = directory.resolve("stock.csv");
        Files.writeString(
                csv,
                "\ufeff"
                        + HEADER
                        + "AIH021,\"Air, Intake \"\"Hose\"\"\",23,1,1,0,0,19.11,24.99\r\n",
                StandardCharsets.UTF_8);
        String wire = Files.readString(convert(csv, 1));
        assertTrue(wire.contains("GS*IB*"));
        assertTrue(
                wire.contains("LIN*1*UP* *VP*AIH021*BP* *VB*A-Premium*BC**VC*19.11*CC*0~"), wire);
        assertTrue(wire.contains("PID*F****Air, Intake \"Hose\"~"));
        assertTrue(wire.contains("REF*WS*Atlanta~REF*WS*California~"));
        assertTrue(wire.contains("QTY*33*23~"));
        assertTrue(wire.contains("CTT*1*1~"));
    }

    @Test
    void invalidColumnsQuotesFlagsAndDelimiterInjectionFail() throws Exception {
        for (String row :
                List.of(
                        "A,Desc,1,2,0,0,0,1,1\n",
                        "A,Desc*inject,1,0,0,0,0,1,1\n",
                        "A,\"unclosed,1,0,0,0,0,1,1\n")) {
            Path csv = directory.resolve("invalid.csv");
            Files.writeString(csv, HEADER + row);
            assertThrows(Exception.class, () -> convert(csv, 1));
        }
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        Inventory846Converter.csvToXml(
                                new ByteArrayInputStream("sku,sku\na,b".getBytes()),
                                OutputStream.nullOutputStream(),
                                Inventory846Profile.sample()));
    }

    @Test
    @EnabledIfSystemProperty(named = "inventory846.samples", matches = "true")
    void providedSampleAllBusinessSegmentsMatch() throws Exception {
        Path csv =
                Path.of(
                        System.getProperty("inventory846.sample-dir"),
                        "All-EDI846_20261006_180632.csv");
        var generated = convert(csv, 153134);
        try (var expected =
                        new SegmentReader(
                                Path.of(
                                        System.getProperty("inventory846.sample-dir"),
                                        "All-EDI846_20261006_180632_001144348.x12"));
                var actual = new SegmentReader(generated)) {
            String e, a;
            long compared = 0;
            while ((e = expected.next()) != null) {
                a = actual.next();
                assertNotNull(a);
                if (!e.startsWith("ISA*")
                        && !e.startsWith("GS*")
                        && !e.startsWith("GE*")
                        && !e.startsWith("IEA*")) assertEquals(e, a, "segment " + compared);
                compared++;
            }
            assertNull(actual.next());
            System.out.println(
                    "846 sample validated: "
                            + compared
                            + " segments; generated="
                            + Files.size(generated));
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "inventory846.large-test", matches = "true")
    void hundredMiBFileWithBoundedHeap() throws Exception {
        Path csv = directory.resolve("large.csv");
        long rows = 0;
        try (var out = Files.newBufferedWriter(csv)) {
            out.write(HEADER);
            String description = "D".repeat(900);
            while (rows < 115000) {
                out.write("SKU" + rows + "," + description + ",1,1,0,0,0,1.00,2.00\n");
                rows++;
            }
        }
        assertTrue(Files.size(csv) > 100L * 1024 * 1024);
        long start = System.nanoTime();
        var x12 = convert(csv, rows);
        System.out.println(
                "846 >100MiB bounded-heap test: input="
                        + Files.size(csv)
                        + " items="
                        + rows
                        + " output="
                        + Files.size(x12)
                        + " seconds="
                        + (System.nanoTime() - start) / 1e9);
    }

    static final class SegmentReader implements AutoCloseable {
        private final Reader reader;

        SegmentReader(Path path) throws IOException {
            reader = new BufferedReader(Files.newBufferedReader(path), 65536);
        }

        String next() throws IOException {
            StringBuilder value = new StringBuilder();
            int c;
            while ((c = reader.read()) != -1) {
                if (c == '~') return value.toString().stripLeading();
                value.append((char) c);
            }
            return value.toString().isBlank() ? null : value.toString();
        }

        public void close() throws IOException {
            reader.close();
        }
    }
}
