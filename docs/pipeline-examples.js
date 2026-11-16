const PIPELINE_EXAMPLES = {
  "catalog": [
    {
      "id": "20000000-0000-4000-8000-000000000001",
      "materialGoodsCode": "CC30",
      "materialGoodsName": "Bút chì 2B CC30"
    },
    {
      "id": "20000000-0000-4000-8000-000000000002",
      "materialGoodsCode": "CC31",
      "materialGoodsName": "Bút chì HB CC31"
    },
    {
      "id": "20000000-0000-4000-8000-000000000003",
      "materialGoodsCode": "GEL027X",
      "materialGoodsName": "Bút gel Thiên Long TL-027 xanh 0.5mm"
    },
    {
      "id": "20000000-0000-4000-8000-000000000004",
      "materialGoodsCode": "GEL027D",
      "materialGoodsName": "Bút gel Thiên Long TL-027 đỏ 0.7mm"
    },
    {
      "id": "20000000-0000-4000-8000-000000000005",
      "materialGoodsCode": "OIL500",
      "materialGoodsName": "Dầu bôi trơn 500ml"
    },
    {
      "id": "20000000-0000-4000-8000-000000000006",
      "materialGoodsCode": "OIL1000",
      "materialGoodsName": "Dầu bôi trơn 1L"
    }
  ],
  "examples": [
    {
      "query": {
        "originalText": "Bút chì 2B CC30",
        "semanticText": "Bút chì 2B CC30",
        "lexicalKey": "BUT CHI 2B CC30",
        "retrievalText": "but chi 2b cc30",
        "tokens": [
          "but",
          "chi",
          "2b",
          "cc30"
        ],
        "attributes": {
          "modelCodes": [
            "CC30"
          ],
          "colors": [],
          "measurements": {},
          "colorCounts": [],
          "pieceCounts": [],
          "productFamilies": [
            "PENCIL"
          ],
          "features": [
            "2b"
          ],
          "colorWildcard": false
        }
      },
      "candidates": [
        {
          "materialGoodsId": "20000000-0000-4000-8000-000000000001",
          "materialGoodsCode": "CC30",
          "materialGoodsName": "Bút chì 2B CC30",
          "score": 1.0,
          "source": "EXACT"
        },
        {
          "materialGoodsId": "20000000-0000-4000-8000-000000000002",
          "materialGoodsCode": "CC31",
          "materialGoodsName": "Bút chì HB CC31",
          "score": 0.8666666666666667,
          "source": "FUZZY"
        },
        {
          "materialGoodsId": "20000000-0000-4000-8000-000000000003",
          "materialGoodsCode": "GEL027X",
          "materialGoodsName": "Bút gel Thiên Long TL-027 xanh 0.5mm",
          "score": 0.2777777777777778,
          "source": "FUZZY"
        },
        {
          "materialGoodsId": "20000000-0000-4000-8000-000000000004",
          "materialGoodsCode": "GEL027D",
          "materialGoodsName": "Bút gel Thiên Long TL-027 đỏ 0.7mm",
          "score": 0.2727272727272727,
          "source": "FUZZY"
        },
        {
          "materialGoodsId": "20000000-0000-4000-8000-000000000005",
          "materialGoodsCode": "OIL500",
          "materialGoodsName": "Dầu bôi trơn 500ml",
          "score": 0.2222222222222222,
          "source": "FUZZY"
        }
      ]
    },
    {
      "query": {
        "originalText": "Bút gel 0.5mm xanh TL-027",
        "semanticText": "Bút gel 0.5mm xanh TL 027",
        "lexicalKey": "BUT GEL 0.5MM XANH TL 027",
        "retrievalText": "but gel 0.5mm xanh tl 027",
        "tokens": [
          "but",
          "gel",
          "0.5mm",
          "xanh",
          "tl",
          "027"
        ],
        "attributes": {
          "modelCodes": [
            "TL-027"
          ],
          "colors": [
            "xanh"
          ],
          "measurements": {
            "TIP_MM": [
              0.5
            ]
          },
          "colorCounts": [],
          "pieceCounts": [],
          "productFamilies": [
            "GEL"
          ],
          "features": [],
          "colorWildcard": false
        }
      },
      "candidates": [
        {
          "materialGoodsId": "20000000-0000-4000-8000-000000000004",
          "materialGoodsCode": "GEL027D",
          "materialGoodsName": "Bút gel Thiên Long TL-027 đỏ 0.7mm",
          "score": 0.5151515151515151,
          "source": "FUZZY"
        },
        {
          "materialGoodsId": "20000000-0000-4000-8000-000000000003",
          "materialGoodsCode": "GEL027X",
          "materialGoodsName": "Bút gel Thiên Long TL-027 xanh 0.5mm",
          "score": 0.4722222222222222,
          "source": "FUZZY"
        },
        {
          "materialGoodsId": "20000000-0000-4000-8000-000000000001",
          "materialGoodsCode": "CC30",
          "materialGoodsName": "Bút chì 2B CC30",
          "score": 0.28,
          "source": "FUZZY"
        },
        {
          "materialGoodsId": "20000000-0000-4000-8000-000000000002",
          "materialGoodsCode": "CC31",
          "materialGoodsName": "Bút chì HB CC31",
          "score": 0.24,
          "source": "FUZZY"
        },
        {
          "materialGoodsId": "20000000-0000-4000-8000-000000000006",
          "materialGoodsCode": "OIL1000",
          "materialGoodsName": "Dầu bôi trơn 1L",
          "score": 0.19999999999999996,
          "source": "FUZZY"
        }
      ]
    },
    {
      "query": {
        "originalText": "Dầu bôi trơn 0.5L",
        "semanticText": "Dầu bôi trơn 0.5L",
        "lexicalKey": "DAU BOI TRON 500ML",
        "retrievalText": "dau boi tron 500ml",
        "tokens": [
          "dau",
          "boi",
          "tron",
          "500ml"
        ],
        "attributes": {
          "modelCodes": [],
          "colors": [],
          "measurements": {
            "VOLUME_ML": [
              500.0
            ]
          },
          "colorCounts": [],
          "pieceCounts": [],
          "productFamilies": [],
          "features": [],
          "colorWildcard": false
        }
      },
      "candidates": [
        {
          "materialGoodsId": "20000000-0000-4000-8000-000000000005",
          "materialGoodsCode": "OIL500",
          "materialGoodsName": "Dầu bôi trơn 500ml",
          "score": 1.0,
          "source": "EXACT"
        },
        {
          "materialGoodsId": "20000000-0000-4000-8000-000000000006",
          "materialGoodsCode": "OIL1000",
          "materialGoodsName": "Dầu bôi trơn 1L",
          "score": 0.7777777777777778,
          "source": "FUZZY"
        },
        {
          "materialGoodsId": "20000000-0000-4000-8000-000000000004",
          "materialGoodsCode": "GEL027D",
          "materialGoodsName": "Bút gel Thiên Long TL-027 đỏ 0.7mm",
          "score": 0.2727272727272727,
          "source": "FUZZY"
        },
        {
          "materialGoodsId": "20000000-0000-4000-8000-000000000003",
          "materialGoodsCode": "GEL027X",
          "materialGoodsName": "Bút gel Thiên Long TL-027 xanh 0.5mm",
          "score": 0.25,
          "source": "FUZZY"
        },
        {
          "materialGoodsId": "20000000-0000-4000-8000-000000000001",
          "materialGoodsCode": "CC30",
          "materialGoodsName": "Bút chì 2B CC30",
          "score": 0.2222222222222222,
          "source": "FUZZY"
        }
      ]
    }
  ]
};

if (typeof module !== "undefined") { module.exports = PIPELINE_EXAMPLES; }
