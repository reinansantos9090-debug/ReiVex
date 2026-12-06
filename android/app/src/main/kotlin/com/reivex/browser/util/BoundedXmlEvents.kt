package com.reivex.browser.util

import android.util.Xml
import java.io.ByteArrayInputStream
import org.xml.sax.SAXException
import org.xml.sax.helpers.AttributesImpl
import org.xml.sax.helpers.DefaultHandler
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException

/** Adapts Android's pull parser to simple handlers without requiring Xerces-only features. */
internal fun parseBoundedXml(bytes: ByteArray, handler: DefaultHandler) {
    val parser = Xml.newPullParser()
    try {
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        parser.setInput(ByteArrayInputStream(bytes), null)
        while (true) {
            when (parser.nextToken()) {
                XmlPullParser.END_DOCUMENT -> return
                XmlPullParser.DOCDECL -> throw SAXException("Declarações DTD não são permitidas.")
                XmlPullParser.START_TAG -> {
                    if (parser.depth > 64 || parser.attributeCount > 128) throw SAXException("XML complexo demais.")
                    val attributes = AttributesImpl()
                    repeat(parser.attributeCount) { index ->
                        val key = parser.getAttributeName(index)
                        attributes.addAttribute(parser.getAttributeNamespace(index).orEmpty(), key, key,
                            parser.getAttributeType(index), parser.getAttributeValue(index))
                    }
                    handler.startElement(parser.namespace, parser.name, parser.name, attributes)
                }
                XmlPullParser.END_TAG -> handler.endElement(parser.namespace, parser.name, parser.name)
                XmlPullParser.ENTITY_REF -> {
                    val text = parser.text ?: throw SAXException("Referência de entidade desconhecida.")
                    val chunk = text.toCharArray()
                    handler.characters(chunk, 0, chunk.size)
                }
                XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.IGNORABLE_WHITESPACE -> {
                    val chunk = parser.text.orEmpty().toCharArray()
                    handler.characters(chunk, 0, chunk.size)
                }
            }
        }
    } catch (failure: XmlPullParserException) {
        throw SAXException("XML inválido.", failure)
    }
}
