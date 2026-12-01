    private fun extractMultiItems(
        source: String,
        blockEndMarker: String,
        defaultCategory: String
    ): MultiItemResult {
        val itemsArr = JSONArray()
        val fragments = mutableListOf<String>()
        val lines = source.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()
        if (lines.isEmpty()) return MultiItemResult(itemsArr, fragments)

        val labelOnlyWords = setOf(
            "결제 정보",
            "결제정보",
            "상품 가격",
            "할인금액",
            "배송비",
            "총 결제금액",
            "결제금액",
            "결제일시",
            "카드종류",
            "승인번호",
            "주문번호",
            "할부기간",
            "구매상점명",
            "주문상품명",
            "사이트주소",
            "고객문의처",
            "받으시는 분",
            "쿠팡가",
            "수량",
            "구매금액",
            "판매자",
            "상점정보",
            "연락처"
        )

        var candidateName = ""
        var lastAddedAmt = -1L

        for (line in lines) {
            if (blockEndMarker.isNotBlank() && line.contains(blockEndMarker, ignoreCase = true)) {
                break
            }

            if (line == ":" || line == "：") {
                continue
            }

            if (labelOnlyWords.contains(line) || labelOnlyWords.any { line.startsWith("$it:") || line.startsWith("$it：") }) {
                candidateName = ""
                continue
            }

            val hasMoney = extractFirstNumber(line) > 0L &&
                (line.contains("원") || Regex("^[+-]?[0-9]{1,3}(?:,[0-9]{3})+$").matches(line))
            val isPureNumber = Regex("^[+-]?[0-9]+(?:\\.[0-9]+)?$").matches(line)

            if (hasMoney) {
                val amt = extractFirstNumber(line)
                if (amt > 0L && candidateName.isNotEmpty()) {
                    if (amt != lastAddedAmt) {
                        itemsArr.put(
                            JSONObject().apply {
                                put("name", candidateName)
                                put("qty", 1)
                                put("amount", amt)
                                put("category", defaultCategory)
                            }
                        )
                        fragments.add(candidateName)
                        lastAddedAmt = amt
                    }
                    fragments.add(line)
                    candidateName = ""
                }
            } else if (!isPureNumber) {
                candidateName = line
                lastAddedAmt = -1L
            }
        }

        return MultiItemResult(itemsArr, fragments)
    }
