package com.jeiel85.badasugi.link

/** 한 PC 와 이름을 맞출 때 할 일 — [NameSync.plan] */
data class NamePlan(
    /** 이 휴대폰 이름 (바꿀 일이 없으면 받은 값 그대로) */
    val myName: String?,
    /** PC 에 보낼 PC 이름 — null = 보내지 않음 */
    val sendPc: String?,
    /** PC 에 보낼 이 휴대폰 이름 — null = 보내지 않음 ("" = 기종 이름으로 되돌림) */
    val sendDevice: String?,
    /** 이 휴대폰에만 붙여 둔 PC 별명을 지운다 (PC 의 이름을 따른다) */
    val dropAlias: Boolean,
)

/**
 * PC 와 휴대폰이 서로의 이름을 함께 쓴다 — 기기마다 이름은 하나이고, 어느 쪽에서 바꿔도 양쪽에 보인다.
 *
 * - **이 휴대폰 이름**(`myName`): 휴대폰에 하나. null = 정한 적 없음, "" = 기종 이름.
 *   PC 마다 그 PC 가 이 휴대폰을 부르던 이름([PcLink.selfName])을 적어 두고, 그것과 지금 PC 가 부르는 이름이
 *   다르면 PC 에서 바꾼 것으로 보고 받는다. 아니면 휴대폰 이름과 다른 PC 에 휴대폰 이름을 보낸다.
 * - **PC 이름**: PC 가 가진 이름을 따른다. 이 휴대폰에서 바꿨는데 PC 에 닿지 않았으면 [PcLink.alias] 에
 *   적어 두었다가 다음에 보낸다 — 그사이 PC 의 이름이 바뀔 때의 이름([PcLink.aliasBase])과 달라졌으면 더 새 이름이니
 *   보내지 않고 따른다. 이름을 맞추기 전(v0.7)에 붙인 별명은 PC 에 별명이 없을 때만 PC 로 올린다.
 */
object NameSync {
    /** 이 휴대폰 이름이 PC 에 보일 모양 */
    fun shown(myName: String, model: String): String = myName.ifEmpty { model }

    fun plan(link: PcLink, names: PcNames, myName: String?, model: String): NamePlan {
        val pcSays = names.deviceName
        var mine = myName
        var sendDevice: String? = null
        when {
            // PC 에서 이 휴대폰 이름을 바꿨다 (기종 이름으로 되돌렸으면 "")
            link.selfName != null && pcSays != link.selfName -> mine = if (pcSays == model) "" else pcSays
            // 처음 맞춘다 — PC 에 붙여 둔 이름이 있으면 그것을 이 휴대폰 이름으로
            mine == null -> if (pcSays != model) mine = pcSays
            pcSays != shown(mine, model) -> sendDevice = mine
        }
        var sendPc: String? = null
        var dropAlias = false
        link.alias?.let { a ->
            when {
                a == names.pcName -> dropAlias = true
                // 적어 둔 뒤 PC 화면이나 다른 휴대폰에서 이름을 바꿨다 — 그 이름이 더 새것
                link.aliasBase != null && names.pcName != link.aliasBase -> dropAlias = true
                // 이미 맞추던 PC = 닿지 않을 때 바꾼 이름 · 처음 맞추는데 PC 에 별명이 없음 = 예전 별명을 올린다
                link.selfName != null || link.aliasBase != null || names.pcName == names.pcHostName -> sendPc = a
                else -> dropAlias = true
            }
        }
        return NamePlan(mine, sendPc, sendDevice, dropAlias)
    }
}
