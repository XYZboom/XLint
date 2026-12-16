package io.github.xyzboom.xlint.analysis

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject

/**
 * Symmetric encoder for [NullabilitySnapshot] protocol JSON.
 * Kept in the model module so producers and consumers share protocol constants
 * and field encoding; the matching parser lives in xlint-core.
 */
object NullabilitySnapshotJson {
    fun encode(snapshot: NullabilitySnapshot): JsonObject {
        val root = JsonObject()
        root.addProperty(SnapshotJsonFields.PROTOCOL_VERSION, snapshot.protocolVersion)
        val array = JsonArray()
        for (fact in snapshot.facts) {
            if (fact.property != NULLABILITY_PROPERTY) continue
            if (fact.value == JavaNullability.UNKNOWN) continue
            val item = JsonObject()
            item.add(SnapshotJsonFields.SUBJECT, encodeSubject(fact.subject))
            item.add(SnapshotJsonFields.ELEMENT, encodeElement(fact.element))
            item.addProperty(SnapshotJsonFields.PROPERTY, fact.property)
            item.addProperty(SnapshotJsonFields.VALUE, fact.value.wireValue)
            array.add(item)
        }
        root.add(SnapshotJsonFields.FACTS, array)
        return root
    }

    fun encodeToString(snapshot: NullabilitySnapshot, pretty: Boolean = true): String {
        val gson = if (pretty) GsonBuilder().setPrettyPrinting().create() else GsonBuilder().create()
        return gson.toJson(encode(snapshot))
    }

    private fun encodeSubject(subject: Subject): JsonObject {
        val objectValue = JsonObject()
        objectValue.addProperty(SnapshotJsonFields.LANGUAGE, subject.language)
        when (subject) {
            is Subject.JavaMethod -> {
                objectValue.addProperty(SnapshotJsonFields.KIND, "method")
                objectValue.addProperty(SnapshotJsonFields.OWNER, subject.owner)
                objectValue.addProperty(SnapshotJsonFields.NAME, subject.name)
                objectValue.addProperty(SnapshotJsonFields.DESCRIPTOR, subject.descriptor)
            }
            is Subject.JavaField -> {
                objectValue.addProperty(SnapshotJsonFields.KIND, "field")
                objectValue.addProperty(SnapshotJsonFields.OWNER, subject.owner)
                objectValue.addProperty(SnapshotJsonFields.NAME, subject.name)
                objectValue.addProperty(SnapshotJsonFields.DESCRIPTOR, subject.descriptor)
            }
            is Subject.Position -> {
                objectValue.addProperty(SnapshotJsonFields.KIND, SnapshotJsonFields.POSITION)
                objectValue.addProperty(SnapshotJsonFields.URI, subject.uri)
                val position = JsonObject()
                position.addProperty(SnapshotJsonFields.LINE, subject.line)
                position.addProperty(SnapshotJsonFields.CHARACTER, subject.character)
                objectValue.add(SnapshotJsonFields.POSITION, position)
            }
        }
        return objectValue
    }

    private fun encodeElement(element: Element): JsonObject {
        val objectValue = JsonObject()
        when (element) {
            Element.Return -> objectValue.addProperty(SnapshotJsonFields.KIND, "return")
            Element.Field -> objectValue.addProperty(SnapshotJsonFields.KIND, "field")
            is Element.Parameter -> {
                objectValue.addProperty(SnapshotJsonFields.KIND, "parameter")
                objectValue.addProperty(SnapshotJsonFields.INDEX, element.index)
            }
        }
        return objectValue
    }
}
