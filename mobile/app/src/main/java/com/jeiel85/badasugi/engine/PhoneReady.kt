package com.jeiel85.badasugi.engine

import com.jeiel85.badasugi.data.Engine
import com.jeiel85.badasugi.data.Settings

/** 고른 방법으로 휴대폰에서 받아 적을 수 없는 까닭 — 할 수 있으면 null. 녹음이 끝난 뒤에야 실패를 알지 않게 미리 본다 */
fun phoneEngineProblem(s: Settings, modelReady: (WhisperModel) -> Boolean, hasKey: (Engine) -> Boolean): String? = when (s.engine) {
    Engine.LOCAL -> if (modelReady(WhisperModel.byId(s.localModel))) null else "받아 적기 모델을 먼저 받아야 해요"
    Engine.GROQ -> if (hasKey(Engine.GROQ)) null else "Groq API 키를 먼저 넣어야 해요"
    Engine.OPENAI -> if (hasKey(Engine.OPENAI)) null else "OpenAI API 키를 먼저 넣어야 해요"
}
