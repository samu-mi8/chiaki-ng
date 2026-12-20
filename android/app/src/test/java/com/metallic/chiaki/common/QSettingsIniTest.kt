// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.common

import com.metallic.chiaki.lib.Target
import org.junit.Assert.*
import org.junit.Test

class QSettingsIniTest
{
	// Same layout and escaping as a profile written by the desktop client, with made-up keys
	private val desktopIni = """
		[General]
		version=2

		[controller_mappings]
		size=0

		[manual_hosts]
		1\host=192.168.1.20
		1\id=0
		1\registered=true
		1\registered_mac="@ByteArray(\x2\xab;\x89\x30\xee)"
		2\host=example.org
		2\id=1
		2\registered=false
		2\registered_mac=@ByteArray(\0\0\0\0\0\0)
		size=2

		[registered_hosts]
		1\ap_bssid=@Invalid()
		1\ap_key=
		1\ap_name=PS5
		1\ap_ssid=
		1\console_pin=1234
		1\rp_key="@ByteArray(\x12\x34V\x9a\xbc\xde\xf0\x11\"3DUfw\x88\x99)"
		1\rp_key_type=0
		1\rp_regist_key=@ByteArray(1a2b3c4d\0\0\0\0\0\0\0\0)
		1\server_mac="@ByteArray(\x2\xab;\x89\x30\xee)"
		1\server_nickname="PS5, living room"
		1\target=1000100
		size=1

		[settings]
		geometry=@Rect(0 28 1280 722)
		window_type=Fullscreen
	""".trimIndent().replace("\n", "\r\n")

	private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

	@Test
	fun unescape_variableLengthHexAndQuotedSemicolon()
	{
		assertEquals("\u0002\u00ab;\u0089\u0030\u00ee", QSettingsIni.unescapeValue("\"\\x2\\xab;\\x89\\x30\\xee\""))
	}

	@Test
	fun unescape_unquotedSemicolonStartsComment()
	{
		assertEquals("value", QSettingsIni.unescapeValue("value ; comment"))
	}

	@Test
	fun unescape_doubleAtIsLiteralAt()
	{
		assertEquals("@ByteArray(x)", QSettingsIni.unescapeValue("@@ByteArray(x)"))
	}

	@Test
	fun array_readsEntriesInOrder()
	{
		val ini = QSettingsIni.parse(desktopIni)
		val hosts = ini.array("manual_hosts")
		assertEquals(2, hosts.size)
		assertEquals("192.168.1.20", hosts[0]["host"])
		assertEquals("example.org", hosts[1]["host"])
		assertEquals("2", ini.value("General", "version"))
		assertTrue(ini.array("controller_mappings").isEmpty())
	}

	@Test
	fun convert_registeredHost()
	{
		val settings = serializedSettingsFromQSettingsIni(desktopIni)
		assertEquals(1, settings.registeredHosts.size)
		val host = settings.registeredHosts[0]
		assertEquals(Target.PS5_1, host.target)
		assertEquals(MacAddress("02:ab:3b:89:30:ee"), host.serverMac)
		assertEquals("PS5, living room", host.serverNickname)
		assertEquals("PS5", host.apName)
		assertNull(host.apBssid)
		assertNull(host.apKey)
		assertNull(host.apSsid)
		assertEquals(0, host.rpKeyType)
		assertArrayEquals("1a2b3c4d".toByteArray() + ByteArray(8), host.rpRegistKey)
		assertArrayEquals(
			bytes(0x12, 0x34, 0x56, 0x9a, 0xbc, 0xde, 0xf0, 0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77, 0x88, 0x99),
			host.rpKey)
	}

	@Test
	fun convert_manualHostsKeepRegistrationOnlyWhenRegistered()
	{
		val settings = serializedSettingsFromQSettingsIni(desktopIni)
		assertEquals(2, settings.manualHosts.size)
		assertEquals("192.168.1.20", settings.manualHosts[0].host)
		assertEquals(MacAddress("02:ab:3b:89:30:ee"), settings.manualHosts[0].serverMac)
		assertEquals("example.org", settings.manualHosts[1].host)
		assertNull(settings.manualHosts[1].serverMac)
	}

	@Test
	fun convert_skipsHostsWithMalformedKeys()
	{
		val ini = desktopIni.replace(Regex("""1\\rp_key=.*"""), "1\\\\rp_key=@ByteArray(short)")
		val settings = serializedSettingsFromQSettingsIni(ini)
		assertTrue(settings.registeredHosts.isEmpty())
		assertEquals(2, settings.manualHosts.size)
	}

	@Test(expected = IniImportException::class)
	fun convert_fileWithoutHosts_throws()
	{
		serializedSettingsFromQSettingsIni("[settings]\nwindow_type=Fullscreen\n")
	}
}
