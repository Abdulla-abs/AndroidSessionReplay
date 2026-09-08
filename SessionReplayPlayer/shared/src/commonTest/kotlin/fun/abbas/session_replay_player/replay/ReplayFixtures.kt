package `fun`.abbas.session_replay_player.replay

/**
 * Inline copies of commonTest/resources/replay JSON fixtures so tests run on all KMP targets.
 */
object ReplayFixtures {
    val minimalFull = """
        {
          "format": "android-session-replay",
          "version": 1,
          "header": {
            "createdAtMs": 1710000000000,
            "screenWidthPx": 1080,
            "screenHeightPx": 2400,
            "density": 3.0,
            "orientation": "portrait",
            "recorderVersion": "0.1.0"
          },
          "frames": [
            {
              "type": "full",
              "timestampMs": 0,
              "screenId": "home",
              "nodes": [
                {
                  "id": 1,
                  "parentId": null,
                  "type": "container",
                  "left": 0,
                  "top": 0,
                  "right": 1080,
                  "bottom": 2400,
                  "visibility": "visible",
                  "alpha": 1.0,
                  "text": null,
                  "children": [2]
                },
                {
                  "id": 2,
                  "parentId": 1,
                  "type": "text",
                  "left": 40,
                  "top": 80,
                  "right": 400,
                  "bottom": 140,
                  "visibility": "visible",
                  "alpha": 1.0,
                  "text": "Hello",
                  "children": []
                }
              ]
            }
          ],
          "events": [
            {
              "type": "click",
              "timestampMs": 100,
              "payload": { "x": 120, "y": 90 }
            }
          ]
        }
    """.trimIndent()

    val multipleFullSnapshots = """
        {
          "format": "android-session-replay",
          "version": 1,
          "header": {
            "createdAtMs": 1710000000000,
            "screenWidthPx": 1080,
            "screenHeightPx": 2400,
            "density": 3.0,
            "orientation": "portrait",
            "recorderVersion": "0.1.0"
          },
          "frames": [
            {
              "type": "full",
              "timestampMs": 0,
              "screenId": "home",
              "nodes": [
                {
                  "id": 1,
                  "parentId": null,
                  "type": "container",
                  "left": 0,
                  "top": 0,
                  "right": 1080,
                  "bottom": 2400,
                  "visibility": "visible",
                  "alpha": 1.0,
                  "text": "Home",
                  "children": []
                }
              ]
            },
            {
              "type": "full",
              "timestampMs": 1000,
              "screenId": "detail",
              "nodes": [
                {
                  "id": 10,
                  "parentId": null,
                  "type": "container",
                  "left": 0,
                  "top": 0,
                  "right": 1080,
                  "bottom": 2400,
                  "visibility": "visible",
                  "alpha": 1.0,
                  "text": "Detail",
                  "children": []
                }
              ]
            }
          ],
          "events": [
            { "type": "click", "timestampMs": 500 },
            { "type": "click", "timestampMs": 1500 }
          ]
        }
    """.trimIndent()

    val invalidHeader = """
        {
          "format": "android-session-replay",
          "version": 1,
          "header": {
            "createdAtMs": 1710000000000,
            "screenWidthPx": 0,
            "screenHeightPx": 2400,
            "density": 3.0,
            "orientation": "portrait",
            "recorderVersion": "0.1.0"
          },
          "frames": [],
          "events": []
        }
    """.trimIndent()

    val invalidNodeTree = """
        {
          "format": "android-session-replay",
          "version": 1,
          "header": {
            "createdAtMs": 1710000000000,
            "screenWidthPx": 1080,
            "screenHeightPx": 2400,
            "density": 3.0,
            "orientation": "portrait",
            "recorderVersion": "0.1.0"
          },
          "frames": [
            {
              "type": "full",
              "timestampMs": 0,
              "screenId": "home",
              "nodes": [
                {
                  "id": 1,
                  "parentId": null,
                  "type": "container",
                  "left": 0,
                  "top": 0,
                  "right": 1080,
                  "bottom": 2400,
                  "visibility": "visible",
                  "alpha": 1.0,
                  "text": null,
                  "children": [99]
                }
              ]
            }
          ],
          "events": []
        }
    """.trimIndent()

    val outOfOrderFrames = """
        {
          "format": "android-session-replay",
          "version": 1,
          "header": {
            "createdAtMs": 1710000000000,
            "screenWidthPx": 1080,
            "screenHeightPx": 2400,
            "density": 3.0,
            "orientation": "portrait",
            "recorderVersion": "0.1.0"
          },
          "frames": [
            {
              "type": "full",
              "timestampMs": 1000,
              "screenId": "later",
              "nodes": [
                {
                  "id": 1,
                  "parentId": null,
                  "type": "container",
                  "left": 0,
                  "top": 0,
                  "right": 100,
                  "bottom": 100,
                  "visibility": "visible",
                  "alpha": 1.0,
                  "children": []
                }
              ]
            },
            {
              "type": "full",
              "timestampMs": 500,
              "screenId": "earlier",
              "nodes": [
                {
                  "id": 2,
                  "parentId": null,
                  "type": "container",
                  "left": 0,
                  "top": 0,
                  "right": 100,
                  "bottom": 100,
                  "visibility": "visible",
                  "alpha": 1.0,
                  "children": []
                }
              ]
            }
          ],
          "events": []
        }
    """.trimIndent()

    val unsupportedVersion = """
        {
          "format": "android-session-replay",
          "version": 99,
          "header": {
            "createdAtMs": 1710000000000,
            "screenWidthPx": 1080,
            "screenHeightPx": 2400,
            "density": 3.0,
            "orientation": "portrait",
            "recorderVersion": "0.1.0"
          },
          "frames": [],
          "events": []
        }
    """.trimIndent()

    val emptyFrames = """
        {
          "format": "android-session-replay",
          "version": 1,
          "header": {
            "createdAtMs": 1710000000000,
            "screenWidthPx": 1080,
            "screenHeightPx": 2400,
            "density": 3.0,
            "orientation": "portrait",
            "recorderVersion": "0.1.0"
          },
          "frames": [],
          "events": []
        }
    """.trimIndent()

    val unknownOptionalField = """
        {
          "format": "android-session-replay",
          "version": 1,
          "header": {
            "createdAtMs": 1710000000000,
            "screenWidthPx": 1080,
            "screenHeightPx": 2400,
            "density": 3.0,
            "orientation": "portrait",
            "recorderVersion": "0.1.0",
            "futureHeaderField": "ignored"
          },
          "frames": [
            {
              "type": "full",
              "timestampMs": 0,
              "screenId": "home",
              "futureFrameField": true,
              "nodes": [
                {
                  "id": 1,
                  "parentId": null,
                  "type": "container",
                  "left": 0,
                  "top": 0,
                  "right": 10,
                  "bottom": 10,
                  "visibility": "visible",
                  "alpha": 1.0,
                  "children": [],
                  "futureNodeField": 42
                }
              ]
            }
          ],
          "events": [],
          "futureRootField": "ignored"
        }
    """.trimIndent()

    val duplicateNodeId = """
        {
          "format": "android-session-replay",
          "version": 1,
          "header": {
            "createdAtMs": 1710000000000,
            "screenWidthPx": 1080,
            "screenHeightPx": 2400,
            "density": 3.0,
            "orientation": "portrait",
            "recorderVersion": "0.1.0"
          },
          "frames": [
            {
              "type": "full",
              "timestampMs": 0,
              "nodes": [
                {
                  "id": 1,
                  "parentId": null,
                  "type": "container",
                  "left": 0,
                  "top": 0,
                  "right": 10,
                  "bottom": 10,
                  "visibility": "visible",
                  "alpha": 1.0,
                  "children": []
                },
                {
                  "id": 1,
                  "parentId": null,
                  "type": "text",
                  "left": 0,
                  "top": 0,
                  "right": 5,
                  "bottom": 5,
                  "visibility": "visible",
                  "alpha": 1.0,
                  "children": []
                }
              ]
            }
          ],
          "events": []
        }
    """.trimIndent()

    val invalidBounds = """
        {
          "format": "android-session-replay",
          "version": 1,
          "header": {
            "createdAtMs": 1710000000000,
            "screenWidthPx": 1080,
            "screenHeightPx": 2400,
            "density": 3.0,
            "orientation": "portrait",
            "recorderVersion": "0.1.0"
          },
          "frames": [
            {
              "type": "full",
              "timestampMs": 0,
              "nodes": [
                {
                  "id": 1,
                  "parentId": null,
                  "type": "container",
                  "left": 100,
                  "top": 0,
                  "right": 10,
                  "bottom": 50,
                  "visibility": "visible",
                  "alpha": 1.0,
                  "children": []
                }
              ]
            }
          ],
          "events": []
        }
    """.trimIndent()

    val invalidParent = """
        {
          "format": "android-session-replay",
          "version": 1,
          "header": {
            "createdAtMs": 1710000000000,
            "screenWidthPx": 1080,
            "screenHeightPx": 2400,
            "density": 3.0,
            "orientation": "portrait",
            "recorderVersion": "0.1.0"
          },
          "frames": [
            {
              "type": "full",
              "timestampMs": 0,
              "nodes": [
                {
                  "id": 1,
                  "parentId": 42,
                  "type": "container",
                  "left": 0,
                  "top": 0,
                  "right": 10,
                  "bottom": 10,
                  "visibility": "visible",
                  "alpha": 1.0,
                  "children": []
                }
              ]
            }
          ],
          "events": []
        }
    """.trimIndent()

    val orphanChild = """
        {
          "format": "android-session-replay",
          "version": 1,
          "header": {
            "createdAtMs": 1710000000000,
            "screenWidthPx": 1080,
            "screenHeightPx": 2400,
            "density": 3.0,
            "orientation": "portrait",
            "recorderVersion": "0.1.0"
          },
          "frames": [
            {
              "type": "full",
              "timestampMs": 0,
              "nodes": [
                {
                  "id": 1,
                  "parentId": null,
                  "type": "container",
                  "left": 0,
                  "top": 0,
                  "right": 10,
                  "bottom": 10,
                  "visibility": "visible",
                  "alpha": 1.0,
                  "children": []
                },
                {
                  "id": 2,
                  "parentId": 1,
                  "type": "text",
                  "left": 0,
                  "top": 0,
                  "right": 5,
                  "bottom": 5,
                  "visibility": "visible",
                  "alpha": 1.0,
                  "children": []
                }
              ]
            }
          ],
          "events": []
        }
    """.trimIndent()

    val cyclicNodes = """
        {
          "format": "android-session-replay",
          "version": 1,
          "header": {
            "createdAtMs": 1710000000000,
            "screenWidthPx": 1080,
            "screenHeightPx": 2400,
            "density": 3.0,
            "orientation": "portrait",
            "recorderVersion": "0.1.0"
          },
          "frames": [
            {
              "type": "full",
              "timestampMs": 0,
              "nodes": [
                {
                  "id": 1,
                  "parentId": 2,
                  "type": "container",
                  "left": 0,
                  "top": 0,
                  "right": 10,
                  "bottom": 10,
                  "visibility": "visible",
                  "alpha": 1.0,
                  "children": [2]
                },
                {
                  "id": 2,
                  "parentId": 1,
                  "type": "container",
                  "left": 0,
                  "top": 0,
                  "right": 10,
                  "bottom": 10,
                  "visibility": "visible",
                  "alpha": 1.0,
                  "children": [1]
                }
              ]
            }
          ],
          "events": []
        }
    """.trimIndent()

    val duplicateChildren = """
        {
          "format": "android-session-replay",
          "version": 1,
          "header": {
            "createdAtMs": 1710000000000,
            "screenWidthPx": 1080,
            "screenHeightPx": 2400,
            "density": 3.0,
            "orientation": "portrait",
            "recorderVersion": "0.1.0"
          },
          "frames": [
            {
              "type": "full",
              "timestampMs": 0,
              "nodes": [
                {
                  "id": 1,
                  "parentId": null,
                  "type": "container",
                  "left": 0,
                  "top": 0,
                  "right": 10,
                  "bottom": 10,
                  "visibility": "visible",
                  "alpha": 1.0,
                  "children": [2, 2]
                },
                {
                  "id": 2,
                  "parentId": 1,
                  "type": "text",
                  "left": 0,
                  "top": 0,
                  "right": 5,
                  "bottom": 5,
                  "visibility": "visible",
                  "alpha": 1.0,
                  "children": []
                }
              ]
            }
          ],
          "events": []
        }
    """.trimIndent()

    val outOfOrderEvents = """
        {
          "format": "android-session-replay",
          "version": 1,
          "header": {
            "createdAtMs": 1710000000000,
            "screenWidthPx": 1080,
            "screenHeightPx": 2400,
            "density": 3.0,
            "orientation": "portrait",
            "recorderVersion": "0.1.0"
          },
          "frames": [
            {
              "type": "full",
              "timestampMs": 0,
              "nodes": [
                {
                  "id": 1,
                  "parentId": null,
                  "type": "container",
                  "left": 0,
                  "top": 0,
                  "right": 10,
                  "bottom": 10,
                  "visibility": "visible",
                  "alpha": 1.0,
                  "children": []
                }
              ]
            }
          ],
          "events": [
            { "type": "click", "timestampMs": 1500 },
            { "type": "click", "timestampMs": 500 }
          ]
        }
    """.trimIndent()

    val corruptedJson = "{ this is not json"

    val fullThenDiff = """
        {
          "format": "android-session-replay",
          "version": 1,
          "header": {
            "createdAtMs": 1710000000000,
            "screenWidthPx": 1080,
            "screenHeightPx": 2400,
            "density": 3.0,
            "orientation": "portrait",
            "recorderVersion": "0.1.0"
          },
          "frames": [
            {
              "type": "full",
              "timestampMs": 0,
              "screenId": "home",
              "nodes": [
                {
                  "id": 1,
                  "parentId": null,
                  "type": "container",
                  "left": 0,
                  "top": 0,
                  "right": 1080,
                  "bottom": 2400,
                  "visibility": "visible",
                  "alpha": 1.0,
                  "children": [2]
                },
                {
                  "id": 2,
                  "parentId": 1,
                  "type": "text",
                  "left": 40,
                  "top": 80,
                  "right": 400,
                  "bottom": 140,
                  "visibility": "visible",
                  "alpha": 1.0,
                  "text": "Hello",
                  "children": []
                }
              ]
            },
            {
              "type": "diff",
              "timestampMs": 100,
              "operations": [
                {
                  "type": "update",
                  "nodeId": 2,
                  "changes": { "text": "Updated" }
                }
              ]
            },
            {
              "type": "diff",
              "timestampMs": 200,
              "operations": [
                {
                  "type": "add",
                  "node": {
                    "id": 3,
                    "parentId": null,
                    "type": "text",
                    "left": 40,
                    "top": 160,
                    "right": 400,
                    "bottom": 220,
                    "visibility": "visible",
                    "alpha": 1.0,
                    "text": "Child",
                    "children": []
                  }
                },
                {
                  "type": "setChildren",
                  "nodeId": 1,
                  "children": [2, 3]
                }
              ]
            },
            {
              "type": "diff",
              "timestampMs": 300,
              "operations": [
                {
                  "type": "setChildren",
                  "nodeId": 1,
                  "children": [2]
                },
                {
                  "type": "remove",
                  "nodeId": 3
                }
              ]
            },
            {
              "type": "full",
              "timestampMs": 1000,
              "screenId": "detail",
              "nodes": [
                {
                  "id": 10,
                  "parentId": null,
                  "type": "container",
                  "left": 0,
                  "top": 0,
                  "right": 1080,
                  "bottom": 2400,
                  "visibility": "visible",
                  "alpha": 1.0,
                  "text": "Detail",
                  "children": []
                }
              ]
            }
          ],
          "events": []
        }
    """.trimIndent()

    val diffWithInvalidRef = """
        {
          "format": "android-session-replay",
          "version": 1,
          "header": {
            "createdAtMs": 1710000000000,
            "screenWidthPx": 1080,
            "screenHeightPx": 2400,
            "density": 3.0,
            "orientation": "portrait",
            "recorderVersion": "0.1.0"
          },
          "frames": [
            {
              "type": "full",
              "timestampMs": 0,
              "screenId": "home",
              "nodes": [
                {
                  "id": 1,
                  "parentId": null,
                  "type": "container",
                  "left": 0,
                  "top": 0,
                  "right": 10,
                  "bottom": 10,
                  "visibility": "visible",
                  "alpha": 1.0,
                  "children": []
                }
              ]
            },
            {
              "type": "diff",
              "timestampMs": 100,
              "operations": [
                {
                  "type": "setChildren",
                  "nodeId": 1,
                  "children": [99]
                }
              ]
            },
            {
              "type": "full",
              "timestampMs": 500,
              "screenId": "recovered",
              "nodes": [
                {
                  "id": 2,
                  "parentId": null,
                  "type": "container",
                  "left": 0,
                  "top": 0,
                  "right": 10,
                  "bottom": 10,
                  "visibility": "visible",
                  "alpha": 1.0,
                  "text": "Recovered",
                  "children": []
                }
              ]
            }
          ],
          "events": []
        }
    """.trimIndent()

    val diffUnknownOperation = """
        {
          "format": "android-session-replay",
          "version": 1,
          "header": {
            "createdAtMs": 1710000000000,
            "screenWidthPx": 1080,
            "screenHeightPx": 2400,
            "density": 3.0,
            "orientation": "portrait",
            "recorderVersion": "0.1.0"
          },
          "frames": [
            {
              "type": "full",
              "timestampMs": 0,
              "screenId": "home",
              "nodes": [
                {
                  "id": 1,
                  "parentId": null,
                  "type": "container",
                  "left": 0,
                  "top": 0,
                  "right": 10,
                  "bottom": 10,
                  "visibility": "visible",
                  "alpha": 1.0,
                  "children": []
                }
              ]
            },
            {
              "type": "diff",
              "timestampMs": 50,
              "operations": [
                { "type": "futureOp", "payload": true }
              ]
            },
            {
              "type": "full",
              "timestampMs": 200,
              "screenId": "next",
              "nodes": [
                {
                  "id": 5,
                  "parentId": null,
                  "type": "container",
                  "left": 0,
                  "top": 0,
                  "right": 10,
                  "bottom": 10,
                  "visibility": "visible",
                  "alpha": 1.0,
                  "children": []
                }
              ]
            }
          ],
          "events": []
        }
    """.trimIndent()

    val diffInvalidThenLateFull = """
        {
          "format": "android-session-replay",
          "version": 1,
          "header": {
            "createdAtMs": 1710000000000,
            "screenWidthPx": 1080,
            "screenHeightPx": 2400,
            "density": 3.0,
            "orientation": "portrait",
            "recorderVersion": "0.1.0"
          },
          "frames": [
            {
              "type": "full",
              "timestampMs": 0,
              "screenId": "home",
              "nodes": [
                {
                  "id": 1,
                  "parentId": null,
                  "type": "container",
                  "left": 0,
                  "top": 0,
                  "right": 10,
                  "bottom": 10,
                  "visibility": "visible",
                  "alpha": 1.0,
                  "text": "Before",
                  "children": []
                }
              ]
            },
            {
              "type": "diff",
              "timestampMs": 100,
              "operations": [
                {
                  "type": "setChildren",
                  "nodeId": 1,
                  "children": [99]
                }
              ]
            },
            {
              "type": "full",
              "timestampMs": 1000,
              "screenId": "later",
              "nodes": [
                {
                  "id": 10,
                  "parentId": null,
                  "type": "container",
                  "left": 0,
                  "top": 0,
                  "right": 10,
                  "bottom": 10,
                  "visibility": "visible",
                  "alpha": 1.0,
                  "text": "Later",
                  "children": []
                }
              ]
            }
          ],
          "events": []
        }
    """.trimIndent()

    val withScreenshotAndResource = """
        {
          "format": "android-session-replay",
          "version": 1,
          "header": {
            "createdAtMs": 1710000000000,
            "screenWidthPx": 1080,
            "screenHeightPx": 2400,
            "density": 3.0,
            "orientation": "portrait",
            "recorderVersion": "0.1.0"
          },
          "resources": [
            {
              "id": "shot-1",
              "type": "image",
              "mimeType": "image/png",
              "width": 2,
              "height": 2,
              "byteSize": 78,
              "sha256": null,
              "data": "iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAYAAABytg0kAAAAEklEQVR42mP8z8BQz0AEYBxVSF+FAP5IDvcWyyH8AAAAAElFTkSuQmCC"
            }
          ],
          "frames": [
            {
              "type": "full",
              "timestampMs": 0,
              "screenId": "home",
              "nodes": [
                {
                  "id": 1,
                  "parentId": null,
                  "type": "image",
                  "left": 0,
                  "top": 0,
                  "right": 100,
                  "bottom": 100,
                  "visibility": "visible",
                  "alpha": 1.0,
                  "children": [],
                  "resourceId": "shot-1"
                }
              ]
            },
            {
              "type": "screenshot",
              "timestampMs": 0,
              "resourceId": "shot-1",
              "sourceWidthPx": 2,
              "sourceHeightPx": 2
            }
          ],
          "events": []
        }
    """.trimIndent()

    val missingNodeResourceId = """
        {
          "format": "android-session-replay",
          "version": 1,
          "header": {
            "createdAtMs": 1710000000000,
            "screenWidthPx": 1080,
            "screenHeightPx": 2400,
            "density": 3.0,
            "orientation": "portrait",
            "recorderVersion": "0.1.0"
          },
          "resources": [],
          "frames": [
            {
              "type": "full",
              "timestampMs": 0,
              "nodes": [
                {
                  "id": 1,
                  "parentId": null,
                  "type": "image",
                  "left": 0,
                  "top": 0,
                  "right": 10,
                  "bottom": 10,
                  "visibility": "visible",
                  "alpha": 1.0,
                  "children": [],
                  "resourceId": "missing-res"
                }
              ]
            }
          ],
          "events": []
        }
    """.trimIndent()

    val missingScreenshotResourceId = """
        {
          "format": "android-session-replay",
          "version": 1,
          "header": {
            "createdAtMs": 1710000000000,
            "screenWidthPx": 1080,
            "screenHeightPx": 2400,
            "density": 3.0,
            "orientation": "portrait",
            "recorderVersion": "0.1.0"
          },
          "resources": [],
          "frames": [
            {
              "type": "full",
              "timestampMs": 0,
              "nodes": [
                {
                  "id": 1,
                  "parentId": null,
                  "type": "container",
                  "left": 0,
                  "top": 0,
                  "right": 10,
                  "bottom": 10,
                  "visibility": "visible",
                  "alpha": 1.0,
                  "children": []
                }
              ]
            },
            {
              "type": "screenshot",
              "timestampMs": 0,
              "resourceId": "no-such",
              "sourceWidthPx": 10,
              "sourceHeightPx": 10
            }
          ],
          "events": []
        }
    """.trimIndent()

    /** Valid Diff then a failing Diff; recovery holds the last good Diff tree. */
    val goodDiffThenInvalidDiff = """
        {
          "format": "android-session-replay",
          "version": 1,
          "header": {
            "createdAtMs": 1710000000000,
            "screenWidthPx": 1080,
            "screenHeightPx": 2400,
            "density": 3.0,
            "orientation": "portrait",
            "recorderVersion": "0.1.0"
          },
          "frames": [
            {
              "type": "full",
              "timestampMs": 0,
              "screenId": "home",
              "nodes": [
                {
                  "id": 1,
                  "parentId": null,
                  "type": "text",
                  "left": 0,
                  "top": 0,
                  "right": 10,
                  "bottom": 10,
                  "visibility": "visible",
                  "alpha": 1.0,
                  "text": "Start",
                  "children": []
                }
              ]
            },
            {
              "type": "diff",
              "timestampMs": 100,
              "operations": [
                {
                  "type": "update",
                  "nodeId": 1,
                  "changes": { "text": "Updated" }
                }
              ]
            },
            {
              "type": "diff",
              "timestampMs": 200,
              "operations": [
                {
                  "type": "setChildren",
                  "nodeId": 1,
                  "children": [99]
                }
              ]
            }
          ],
          "events": []
        }
    """.trimIndent()

    /** Full at 0, Screenshot-only at 500 (no co-timed Full/Diff). */
    val fullThenScreenshotOnly = """
        {
          "format": "android-session-replay",
          "version": 1,
          "header": {
            "createdAtMs": 1710000000000,
            "screenWidthPx": 1080,
            "screenHeightPx": 2400,
            "density": 3.0,
            "orientation": "portrait",
            "recorderVersion": "0.1.0"
          },
          "resources": [
            {
              "id": "shot-later",
              "type": "image",
              "mimeType": "image/png",
              "width": 2,
              "height": 2,
              "byteSize": 78,
              "sha256": null,
              "data": "iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAYAAABytg0kAAAAEklEQVR42mP8z8BQz0AEYBxVSF+FAP5IDvcWyyH8AAAAAElFTkSuQmCC"
            }
          ],
          "frames": [
            {
              "type": "full",
              "timestampMs": 0,
              "screenId": "home",
              "nodes": [
                {
                  "id": 1,
                  "parentId": null,
                  "type": "container",
                  "left": 0,
                  "top": 0,
                  "right": 10,
                  "bottom": 10,
                  "visibility": "visible",
                  "alpha": 1.0,
                  "children": []
                }
              ]
            },
            {
              "type": "screenshot",
              "timestampMs": 500,
              "resourceId": "shot-later",
              "sourceWidthPx": 2,
              "sourceHeightPx": 2
            }
          ],
          "events": []
        }
    """.trimIndent()
}
