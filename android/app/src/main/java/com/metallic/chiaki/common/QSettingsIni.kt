// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.common

import com.metallic.chiaki.lib.Target
import java.io.IOException

/**
 * Minimal reader for the INI files QSettings writes, which is what the chiaki-ng desktop
 * client uses for its settings and profiles (e.g. chiaki-ng-Default.ini).
 *
 * Only what is needed to read hosts is supported: sections, `\`-separated array keys,
 * quoted values, C-style escapes (including Qt's variable length `\x` escapes) and
 * `@ByteArray(...)` values. Lists and other `@Type(...)` variants are kept as plain strings.
 */
class QSettingsIni private constructor(private val sections: Map<String, Map<String, String>>)
{
	companion object
	{
		private const val GENERAL_SECTION = "General"

		fun parse(text: String): QSettingsIni
		{
			val sections = LinkedHashMap<String, LinkedHashMap<String, String>>()
			var section = sections.getOrPut(GENERAL_SECTION) { LinkedHashMap() }
			for(rawLine in text.removePrefix("\uFEFF").lineSequence())
			{
				val line = rawLine.trim()
				if(line.isEmpty() || line.startsWith(";") || line.startsWith("#"))
					continue
				if(line.startsWith("[") && line.endsWith("]"))
				{
					val name = unescapeKey(line.substring(1, line.length - 1).trim())
					section = sections.getOrPut(name) { LinkedHashMap() }
					continue
				}
				val eq = line.indexOf('=')
				if(eq <= 0)
					continue
				val key = unescapeKey(line.substring(0, eq).trim())
				section[key] = unescapeValue(line.substring(eq + 1).trim())
			}
			return QSettingsIni(sections)
		}

		/** Keys are percent-encoded by QSettings, with `\` as the group separator. */
		private fun unescapeKey(key: String): String
		{
			if(!key.contains('%'))
				return key
			val sb = StringBuilder()
			var i = 0
			while(i < key.length)
			{
				val c = key[i]
				if(c == '%' && i + 2 < key.length)
				{
					val code = key.substring(i + 1, i + 3).toIntOrNull(16)
					if(code != null)
					{
						sb.append(code.toChar())
						i += 3
						continue
					}
				}
				sb.append(c)
				i++
			}
			return sb.toString()
		}

		private fun isHexDigit(c: Char) = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'
		private fun isOctDigit(c: Char) = c in '0'..'7'

		/** Port of the relevant part of QSettingsPrivate::iniUnescapedStringList. */
		internal fun unescapeValue(value: String): String
		{
			val sb = StringBuilder()
			var inQuotes = false
			var i = 0
			while(i < value.length)
			{
				val c = value[i++]
				when
				{
					c == '"' -> inQuotes = !inQuotes
					c == ';' && !inQuotes ->
					{
						// trailing comment
						while(sb.isNotEmpty() && sb.last() == ' ')
							sb.setLength(sb.length - 1)
						break
					}
					c == '\\' && i < value.length ->
					{
						val e = value[i++]
						when(e)
						{
							'a' -> sb.append('\u0007')
							'b' -> sb.append('\b')
							'f' -> sb.append('\u000c')
							'n' -> sb.append('\n')
							'r' -> sb.append('\r')
							't' -> sb.append('\t')
							'v' -> sb.append('\u000b')
							'"', '?', '\'', '\\' -> sb.append(e)
							'x' ->
							{
								var code = 0
								var digits = 0
								while(i < value.length && isHexDigit(value[i]))
								{
									code = code * 16 + Character.digit(value[i], 16)
									i++
									digits++
								}
								if(digits > 0)
									sb.append(code.toChar())
							}
							else ->
							{
								if(isOctDigit(e))
								{
									var code = e - '0'
									while(i < value.length && isOctDigit(value[i]))
									{
										code = code * 8 + (value[i] - '0')
										i++
									}
									sb.append(code.toChar())
								}
								// unknown escapes are dropped, like Qt does
							}
						}
					}
					else -> sb.append(c)
				}
			}
			val result = sb.toString()
			// "@@" is how QSettings escapes a plain string that starts with "@"
			return if(result.startsWith("@@")) result.substring(1) else result
		}
	}

	fun value(section: String, key: String): String? = sections[section]?.get(key)

	/** Entries of an array written with QSettings::beginWriteArray, in order. */
	fun array(section: String): List<Map<String, String>>
	{
		val values = sections[section] ?: return listOf()
		val size = values["size"]?.toIntOrNull() ?: return listOf()
		return (1..size).map { index ->
			val prefix = "$index\\"
			values.filterKeys { it.startsWith(prefix) }.mapKeys { it.key.removePrefix(prefix) }
		}
	}
}

/** Returns null for missing or @Invalid() values, and for empty strings. */
fun Map<String, String>.iniString(key: String): String? =
	this[key]?.takeIf { it.isNotEmpty() && it != "@Invalid()" }

/** Decodes a `@ByteArray(...)` value. QSettings maps each byte to one Latin-1 character. */
fun Map<String, String>.iniByteArray(key: String): ByteArray?
{
	val value = this[key] ?: return null
	if(!value.startsWith("@ByteArray(") || !value.endsWith(")"))
		return null
	val inner = value.substring("@ByteArray(".length, value.length - 1)
	if(inner.any { it.code > 0xff })
		return null
	return ByteArray(inner.length) { inner[it].code.toByte() }
}

private const val SESSION_AUTH_SIZE = 0x10
private const val RP_KEY_SIZE = 0x10

class IniImportException(message: String): IOException(message)

/**
 * Converts the hosts of a chiaki-ng desktop settings file into the format used by the
 * Android JSON import. Registered hosts with missing or malformed keys are skipped.
 */
fun serializedSettingsFromQSettingsIni(text: String): SerializedSettings
{
	val ini = QSettingsIni.parse(text)
	val registeredEntries = ini.array("registered_hosts")
	val manualEntries = ini.array("manual_hosts")
	if(registeredEntries.isEmpty() && manualEntries.isEmpty())
		throw IniImportException("No registered or manual hosts found in this file")

	val registeredHosts = registeredEntries.mapNotNull { entry ->
		val mac = entry.iniByteArray("server_mac")?.takeIf { it.size == MacAddress.LENGTH } ?: return@mapNotNull null
		val registKey = entry.iniByteArray("rp_regist_key")?.takeIf { it.size == SESSION_AUTH_SIZE } ?: return@mapNotNull null
		val rpKey = entry.iniByteArray("rp_key")?.takeIf { it.size == RP_KEY_SIZE } ?: return@mapNotNull null
		SerializedRegisteredHost(
			target = Target.fromValue(entry.iniString("target")?.toIntOrNull() ?: Target.PS4_10.value),
			apSsid = entry.iniString("ap_ssid"),
			apBssid = entry.iniString("ap_bssid"),
			apKey = entry.iniString("ap_key"),
			apName = entry.iniString("ap_name"),
			serverMac = MacAddress(mac),
			serverNickname = entry.iniString("server_nickname"),
			rpRegistKey = registKey,
			rpKeyType = entry.iniString("rp_key_type")?.toIntOrNull() ?: 0,
			rpKey = rpKey
		)
	}

	val manualHosts = manualEntries.mapNotNull { entry ->
		val host = entry.iniString("host")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
		val registered = entry.iniString("registered")?.toBoolean() ?: false
		val mac = if(registered)
			entry.iniByteArray("registered_mac")?.takeIf { it.size == MacAddress.LENGTH }?.let { MacAddress(it) }
		else
			null
		SerializedManualHost(host, mac)
	}

	if(registeredEntries.isNotEmpty() && registeredHosts.isEmpty() && manualHosts.isEmpty())
		throw IniImportException("The registered hosts in this file have invalid keys")

	return SerializedSettings(registeredHosts, manualHosts)
}
