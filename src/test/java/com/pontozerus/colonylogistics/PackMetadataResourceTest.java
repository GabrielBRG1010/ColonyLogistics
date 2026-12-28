package com.pontozerus.colonylogistics;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Guarda contra regressão do crash da aba Logistics (0.1.1):
 * sem {@code pack.mcmeta} na raiz do JAR, {@code Pack.readPackInfo} retorna {@code null},
 * o Forge loga {@code Missing metadata in pack mod:colonylogistics} e NÃO adiciona o
 * {@code PackResources} do mod em {@code mod_resources} — escondendo XML, PNG e lang.
 * Não carrega classes do Minecraft: apenas lê recursos do classpath (build/resources/main).
 */
class PackMetadataResourceTest
{
    private static byte[] readBytes(final String resource) throws Exception
    {
        try (InputStream in = PackMetadataResourceTest.class.getResourceAsStream(resource))
        {
            assertNotNull(in, "Recurso ausente no classpath: " + resource);
            return in.readAllBytes();
        }
    }

    private static String readStrictUtf8(final String resource) throws Exception
    {
        final byte[] bytes = readBytes(resource);
        try
        {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        }
        catch (final CharacterCodingException e)
        {
            throw new AssertionError("Recurso não é UTF-8 válido: " + resource, e);
        }
    }

    @Test
    void packMcmetaExistsAtRootWithPackFormat15() throws Exception
    {
        final String mcmeta = readStrictUtf8("/pack.mcmeta");
        assertTrue(mcmeta.contains("\"pack\""), "pack.mcmeta precisa ter objeto 'pack': " + mcmeta);
        final Matcher m = Pattern.compile("\"pack_format\"\\s*:\\s*(\\d+)").matcher(mcmeta);
        assertTrue(m.find(), "pack.mcmeta sem pack_format inteiro: " + mcmeta);
        assertEquals(15, Integer.parseInt(m.group(1)), "pack_format esperado para 1.20.1");
    }

    @Test
    void warehouseTabXmlIconAndLangArePresentOnClasspath() throws Exception
    {
        final String xml = readStrictUtf8("/assets/colonylogistics/gui/layouthuts/layoutwarehouselogistics.xml");
        for (final String id : List.of("id=\"peer\"", "id=\"item\"", "id=\"qty\"", "id=\"send\"", "id=\"pickup\""))
        {
            assertTrue(xml.contains(id), "XML sem controle esperado: " + id);
        }
        final byte[] icon = readBytes("/assets/colonylogistics/textures/gui/modules/warehouse_logistics.png");
        assertTrue(icon.length > 8, "Ícone da aba PNG está vazio");
    }

    @Test
    void everyXmlLangKeyExistsInAllThreeLangFilesInValidUtf8() throws Exception
    {
        final String xml = readStrictUtf8("/assets/colonylogistics/gui/layouthuts/layoutwarehouselogistics.xml");
        final Matcher m = Pattern.compile("\\$\\(([a-zA-Z0-9_.]+)\\)").matcher(xml);
        final List<String> keys = new ArrayList<>();
        while (m.find())
        {
            keys.add(m.group(1));
        }
        assertFalse(keys.isEmpty(), "XML deveria ter chaves $(...) de tradução");

        for (final String lang : List.of("en_us", "pt_br", "pt_pt"))
        {
            final String json = readStrictUtf8("/assets/colonylogistics/lang/" + lang + ".json");
            assertFalse(json.contains("Ã"), "Mojibake detectado em " + lang + ".json");
            for (final String key : keys)
            {
                final Matcher kv = Pattern.compile(
                        Pattern.quote("\"" + key + "\"") + "\\s*:\\s*\"([^\"]+)\"").matcher(json);
                assertTrue(kv.find(), "Chave " + key + " ausente ou vazia em " + lang + ".json");
            }
        }
    }

    @Test
    void processedModsTomlDeclaresVersion012() throws Exception
    {
        final String toml = readStrictUtf8("/META-INF/mods.toml");
        assertTrue(toml.contains("modId=\"colonylogistics\""), "mods.toml sem modId colonylogistics");
        assertTrue(toml.contains("version=\"0.1.2\""), "mods.toml precisa declarar version=\"0.1.2\": " + toml);
        assertFalse(toml.contains("${mod_version}"), "mods.toml não teve placeholders expandidos");
    }
}
