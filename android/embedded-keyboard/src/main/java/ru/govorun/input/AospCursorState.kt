/*
 * Copyright (C) 2012 The Android Open Source Project
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * Unless required by applicable law or agreed to in writing, software distributed under the
 * License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND.
 * See the License for the specific language governing permissions and limitations under it.
 *
 * Govorun adaptation: extract RichInputConnection's expected-selection reconciliation;
 * reject updates when the position is unknown. No editor text is cached or logged here.
 */
package ru.govorun.input

class AospCursorState {
    private var expectedStart = -1
    private var expectedEnd = -1

    fun expect(start: Int, end: Int) {
        expectedStart = start
        expectedEnd = end
    }

    fun reset() = expect(-1, -1)

    fun isBelatedExpectedUpdate(oldSelStart: Int, newSelStart: Int, oldSelEnd: Int, newSelEnd: Int): Boolean {
        if (expectedStart < 0 || expectedEnd < 0) return false
        if (expectedStart == newSelStart && expectedEnd == newSelEnd) return true
        if (expectedStart == oldSelStart && expectedEnd == oldSelEnd) return false
        return newSelStart == newSelEnd &&
                (newSelStart - oldSelStart) * (expectedStart - newSelStart).toLong() >= 0 &&
                (newSelEnd - oldSelEnd) * (expectedEnd - newSelEnd).toLong() >= 0
    }
}
