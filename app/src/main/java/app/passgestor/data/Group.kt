package app.passgestor.data

import org.json.JSONArray

data class GroupMember(val userId: String, val manager: Boolean)

data class Group(val id: String, val name: String, val members: List<GroupMember>) {
    val managerCount: Int get() = members.count { it.manager }
}

/** Converte o JSON de `Session.listGroups()` (docs/CONTRATO.md). */
fun parseGroups(json: String): List<Group> {
    val arr = JSONArray(json)
    return List(arr.length()) { i ->
        val o = arr.getJSONObject(i)
        val m = o.optJSONArray("members") ?: JSONArray()
        Group(
            id = o.str("id"),
            name = o.str("name"),
            members = List(m.length()) { j ->
                val x = m.getJSONObject(j)
                GroupMember(userId = x.str("userId"), manager = x.optBoolean("manager"))
            },
        )
    }
}
