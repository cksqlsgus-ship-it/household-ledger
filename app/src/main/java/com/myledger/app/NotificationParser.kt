    private fun extractRepeatedCustomItems(
        source: String,
        template: ParserTemplate,
        defaultCategory: String
    ): List<ItemCandidate> {
        val mode = template.itemMode.trim().uppercase(Locale.KOREA)
        val blockEnd = template.multiItemBlockEnd.trim()
        val effectiveSource = if (blockEnd.isNotEmpty()) {
            val endIdx = findMarkerIndex(source, blockEnd, 0)
            if (endIdx > 0) source.substring(0, endIdx) else source
        } else {
            source
        }

        val results = mutableListOf<ItemCandidate>()
        if (effectiveSource.isBlank()) return results

        if (mode == "FIXED") {
            val fixedName = template.itemValue.trim()
            if (fixedName.isNotEmpty()) {
                val qty = extractQuantityFromText(fixedName).coerceAtLeast(1)
                val amt = extractFirstNumber(effectiveSource)
                results.add(ItemCandidate(fixedName, 0, effectiveSource.length, fixedName, qty, amt, defaultCategory))
            }
            return results
        }

        if (mode == "BETWEEN" || mode == "BETWEEN_INCLUDE_START" || mode == "BETWEEN_INCLUDE_END" || mode == "BETWEEN_INCLUSIVE") {
            val s = template.itemStart.trim()
            val e = template.itemEnd.trim()
            if (s.isEmpty() && e.isEmpty()) return results

            val incStart = (mode == "BETWEEN_INCLUDE_START")
            val incEnd = (mode == "BETWEEN_INCLUDE_END" || mode == "BETWEEN_INCLUSIVE")

            var cursor = 0
            var guard = 0
            while (cursor < effectiveSource.length && guard < 200) {
                guard++
                val sIdx = if (s.isNotEmpty()) findMarkerIndex(effectiveSource, s, cursor) else cursor
                if (sIdx < 0) break

                val searchEndFrom = if (s.isNotEmpty()) sIdx + s.length else cursor
                val eIdx = if (e.isNotEmpty()) findMarkerIndex(effectiveSource, e, searchEndFrom) else effectiveSource.length
                if (eIdx < 0) break

                val contentStart = if (s.isNotEmpty()) {
                    if (incStart) sIdx else sIdx + s.length
                } else {
                    cursor
                }
                val contentEnd = if (e.isNotEmpty()) {
                    if (incEnd) (eIdx + e.length).coerceAtMost(effectiveSource.length) else eIdx
                } else {
                    effectiveSource.length
                }

                if (contentEnd > contentStart) {
                    val rawChunk = effectiveSource.substring(contentStart, contentEnd).trim()
                    if (rawChunk.isNotEmpty()) {
                        val qty = extractQuantityFromText(rawChunk).coerceAtLeast(1)
                        val amt = extractFirstNumber(rawChunk)
                        results.add(
                            ItemCandidate(
                                name = rawChunk,
                                startIndex = contentStart,
                                endIndex = contentEnd,
                                rawFragment = rawChunk,
                                qty = qty,
                                amount = amt,
                                category = defaultCategory
                            )
                        )
                    }
                }

                val nextCursor = if (e.isNotEmpty()) (eIdx + e.length).coerceAtLeast(contentStart + 1) else contentEnd.coerceAtLeast(contentStart + 1)
                if (nextCursor <= cursor) break
                cursor = nextCursor
            }
            return results
        }

        if (mode == "AFTER") {
            val anchor = template.itemStart.trim().ifEmpty { template.itemValue.trim() }
            if (anchor.isEmpty()) return results

            val positions = mutableListOf<Int>()
            var pos = 0
            while (pos < effectiveSource.length) {
                val found = findMarkerIndex(effectiveSource, anchor, pos)
                if (found < 0) break
                positions.add(found)
                pos = (found + anchor.length).coerceAtLeast(pos + 1)
            }

            for (i in positions.indices) {
                val startPos = positions[i] + anchor.length
                val endPos = if (i + 1 < positions.size) positions[i + 1] else effectiveSource.length
                if (endPos > startPos) {
                    val segment = effectiveSource.substring(startPos, endPos).trim()
                    val firstLine = segment.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
                    if (firstLine.isNotEmpty()) {
                        val qty = extractQuantityFromText(segment).coerceAtLeast(1)
                        val amt = extractFirstNumber(segment)
                        results.add(
                            ItemCandidate(
                                name = firstLine,
                                startIndex = startPos,
                                endIndex = endPos,
                                rawFragment = firstLine,
                                qty = qty,
                                amount = amt,
                                category = defaultCategory
                            )
                        )
                    }
                }
            }
            return results
        }

        if (mode == "BEFORE") {
            val anchor = template.itemEnd.trim().ifEmpty { template.itemValue.trim() }
            if (anchor.isEmpty()) return results

            var prevEnd = 0
            var pos = 0
            while (pos < effectiveSource.length) {
                val found = findMarkerIndex(effectiveSource, anchor, pos)
                if (found < 0) break
                if (found > prevEnd) {
                    val segment = effectiveSource.substring(prevEnd, found).trim()
                    val lastLine = segment.lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() }.orEmpty()
                    if (lastLine.isNotEmpty()) {
                        val qty = extractQuantityFromText(segment).coerceAtLeast(1)
                        val amt = extractLastNumber(segment)
                        results.add(
                            ItemCandidate(
                                name = lastLine,
                                startIndex = prevEnd,
                                endIndex = found,
                                rawFragment = lastLine,
                                qty = qty,
                                amount = amt,
                                category = defaultCategory
                            )
                        )
                    }
                }
                prevEnd = (found + anchor.length).coerceAtLeast(prevEnd + 1)
                pos = prevEnd
            }
            return results
        }

        return results
    }
