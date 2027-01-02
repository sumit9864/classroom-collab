# Classroom Collaboration

A LAN-based real-time classroom collaboration desktop app where a teacher hosts a session and students join over the local network — no internet, no cloud, no accounts required.

---

## Phase 2C · Whiteboard page data and history

This development checkpoint uses the v8 interface. The teacher still sees one whiteboard. Phase 2D will add navigation and synchronize page changes with students in v9.

The teacher can now hold multiple pages in memory behind the existing editor. Each page keeps its own ink, erasures, shapes, text, annotations, canvas size and 100 most recent undoable edits. A clear can be undone even after leaving the page and returning. Page numbers can change without moving the history to another page.

To check page behavior independently, run `mvn -Dtest=WhiteboardPagesTest test`. The JavaFX integration suite also checks switching during typing and resizing, the size and history controls, and the content sent to a student who joins later.

## v8 · Responsive whiteboard

[Board at 85%](docs/Whiteboard-v8.png) · [Same window with the student list open at 74%](docs/Whiteboard-v8-roster.png)

The teacher chooses the shared board size. Each window starts in **Fit**, which keeps the whole board visible. Open the student list or resize the window and the board scales automatically. Margins appear when the available space and the board have different proportions. You can draw anywhere inside the board.

## v7 · Teacher drawing controls

[Light preview](docs/Whiteboard-v7.png) · [Dark preview](docs/Whiteboard-v7-dark.png) · [Roadmap and progress](docs/APPROVED_DESIGN_AND_PLAN.md)

The screenshots show sample lesson content rendered by the packaged app. Each new session starts with a blank 1280 × 720 whiteboard. The pen starts at 3 px in black. Draw immediately or choose any shape. Picking a color is optional.

- Use the left rail to select and resize, draw freehand, erase, draw a rectangle, ellipse, line or arrow, or enter text. Hover over an icon for its name. The last button deletes a selected shape.
- The six quick colors appear beside the drawing tools. A check identifies the active color. The palette hides during selection and erasing without moving the board. The selected ink and width carry over to Slides and back.
- Use **Board** for the base layer and **Annotate** for temporary notes. The width control in the bottom bar opens a 1–12 px slider. The dimensions control changes the whiteboard preset. Each slide keeps its own aspect ratio.
- The **Clear** menu offers separate layer actions. At narrow widths it uses a layers icon. Undo and redo follow the active board or slide. Use Ctrl+Z, Ctrl+Y or Ctrl+Shift+Z outside text editing. Delete removes the selected shape. While typing, the text field handles editing shortcuts.
- On dark whiteboards pure black ink appears light for readability. Its saved and transmitted color remains black. Slide annotations retain their original colors. The background dots are a local drawing guide.
- Students see the shared content and keep their own zoom and theme. Only the teacher gets the drawing controls.

## v6 · Session setup and shared workspace

Phase 1 of the [redesign plan](docs/APPROVED_DESIGN_AND_PLAN.md) covers the Teacher and Student forms and the controls around all four modules. The [screen designs](docs/Classroom-Collab-Updated.pdf) show the full target application. The [roadmap](docs/Classroom-Collab-Roadmap.pdf) schedules changes inside each module. Phases 2A–2C are complete. Live page navigation follows in 2D.

## Features

- **Session Join & Authentication** — Students connect using the teacher's local IP address and a display name. An authentication handshake confirms the connection before any content is shared.
- **Shared Whiteboard** — A real-time freehand drawing canvas visible to all students. Supports pen colors, stroke widths, eraser, undo/redo, and a separate annotation overlay layer.
- **Shape & Object Tools** — Draw rectangles, ellipses, lines, arrows, and text boxes directly on the whiteboard. Shapes are selectable, movable, and resizable.
- **PowerPoint Slide Sharing** — Teacher loads a `.pptx` file which is rendered server-side and broadcast to all students as high-resolution slide images. Supports forward/backward navigation and per-slide annotations that persist when switching slides.
- **PPT Export with Markings** — Teacher can export the annotated presentation as a new `.pptx` file with all whiteboard drawings baked in as native PowerPoint shapes.
- **Real-Time Code Sharing** — A shared code editor panel where the teacher can type and broadcast code snippets live to all students.
- **Files** — Teacher can select and send one or more files of any type to all connected students simultaneously. Students can save files individually or download everything as a ZIP archive.
- **Zoom on every tab** — Teachers and students can adjust each tab independently. The zoom controls stay at the bottom of the window.
- **Live Student List** — The teacher sees a live roster of all connected students, updated automatically as students join or leave.
- **Light / Dark Theme** — Toggle between a light and dark UI theme at any time during the session.

---

## Tech Stack

| Component         | Technology                              |
|-------------------|-----------------------------------------|
| Language          | Java 17                                 |
| Build Tool        | Apache Maven 3.9.14                     |
| UI Framework      | JavaFX 17.0.13                          |
| Networking        | Java TCP Sockets (`java.net`)           |
| Serialization     | Java Object Serialization (`java.io`)   |
| PPT Parsing       | Apache POI 5.3.0 (`poi-ooxml`)          |
| Testing           | JUnit Jupiter 5.10.2                    |

---

## Architecture Overview

The app uses a direct TCP server/client model entirely within the local network. The teacher's machine runs a `ServerSocket` that accepts one TCP connection per student, each handled by a dedicated `ClientHandler` thread. All data — whiteboard strokes, shapes, slide images, code, and files — is wrapped in serialized `Message` objects containing a `MessageType` enum and a typed payload, then dispatched via a prioritized async broadcast queue. Students are purely receive-only; they connect as clients, receive a full state snapshot on join, and then receive incremental updates in real time. The session lives in memory. The student app writes incoming file data to temporary files until you save a copy or close the session.

---

## Prerequisites

- **JDK 17** or later (must be on `PATH`)
- **Apache Maven 3.6+** (must be on `PATH`)
- Teacher and student machines must be on the **same LAN or subnet** (e.g. the same Wi-Fi network or wired switch). The teacher's machine firewall must allow inbound TCP connections on the chosen port.

---

## Build

Open a terminal in the extracted project folder containing `pom.xml` and run the following command.

```bash
mvn clean package
```

This compiles the sources, runs the unit tests and produces the executable JAR shown below.

```
target/classroom-collab-1.0-SNAPSHOT.jar
```

To run just the unit tests, use the following command.

```bash
mvn test
```

To also exercise the login windows, zoom controls, local TCP transfers and PowerPoint export, run the JavaFX integration tests on a desktop with a display. The tests start their own teacher and student sessions.

```bash
mvn -Dtest=ClassroomUiIT test
```

---

## Run

Use this version of the app on both the teacher and student computers. Select the role at login.

### Launch the application

With JDK 17 and Maven installed, you can start directly from the project folder.

```bash
mvn clean javafx:run
```

You can also launch the packaged JAR after building it. Maven bundles JavaFX for the build platform. Build separately on Windows and Linux if your classroom uses both.

```bash
java -jar target/classroom-collab-1.0-SNAPSHOT.jar
```

### Session controls

- The sun or moon changes the appearance of the current window, including the setup screen. Each user keeps their own theme. The interface uses bundled [DM Sans](src/main/resources/fonts/dm-sans-LICENSE.txt).
- In narrow windows, the introduction gives way to the form. In class, hover over a module icon for its name. Use Tab to move between controls and Enter to submit the form.
- Select the student count between **Live** and **End session** to open the roster on the right. Select the count again or use the close button to reclaim that space.
- **Lock tabs** brings students to your current module, including students who join later. **Unlock tabs** allows independent navigation. Students can always change their own theme and zoom.
- **Leave** disconnects one student. **End session** closes the teacher window and ends the class for everyone. Save received files and export marked slides before ending the class.

### Ink colors and code font

- Open the multicolor button below the quick colors to choose among 130 swatches. Use the first column for black, grays and white. For a custom color, enter a six-digit value such as `#3355FF` in **Hex** and press Enter or click **Apply**. The choice applies to new ink, shapes and text on the whiteboard and slides.
- Both code views and the line numbers use bundled Maple Mono Regular. There is no font installation step. The application falls back to the system monospace font if the bundled font cannot load. The font is distributed under the SIL Open Font License 1.1 in [MapleMono-LICENSE.txt](src/main/resources/fonts/MapleMono-LICENSE.txt).

### Text and selection

- The text background is transparent. Pick an ink color that contrasts with the board or slide. The black dotted guide is visible only to the teacher while placing or editing a box. Saved text has no visible border. Click anywhere within the original text area to reopen it with **Text Box**.

- Choose **Text Box** and click to type or drag to set the box width. Click existing text with the same tool or double-click it with **Select/Resize**.
- **Students see a live preview while you type.** Enter inserts a line. Click outside or press Ctrl+Enter to finish. Escape cancels the edit for everyone. An entire saved edit counts as one undo step. Clear the text and finish to remove the box.
- With **Select/Resize**, click a smaller shape inside a larger one to select it. Hold Ctrl or Alt and click repeatedly at the same point to cycle through overlapping objects.
- The eraser updates student screens while you drag. Releasing the pointer finishes one undoable stroke.

### Presenting slides

Open a .pptx file in **Slides**. The app shows the first slide as soon as it is ready and prepares the next one in the background. It caches up to five rendered slides. Use the arrows or Page Up and Page Down to move between slides. Home and End jump to the first and last slide. While editing text these keys control the caret.

### Drawing and undo

- The whiteboard opens at **1280x720 (Large)**. Choose **800x500 (Small)** for a smaller drawing area.
- **Freehand** starts at width **3**. It smooths small hand movements and draws a solid line with round ends. A click places a dot. Zooming in redraws the curve at higher resolution.
- **Arrow** starts when you drag. A click alone leaves the page and undo history unchanged.
- **Clear board** removes strokes and shapes from the base layer of the current board or slide. **Clear annotations** removes only the annotation layer. One **Undo** restores the cleared layer, and **Redo** clears it again.
- The whiteboard and each PPT slide keep separate histories of up to 100 edits during the session. A new edit after undo replaces the pending redo history. Clearing an empty layer has no effect.

### Zoom and canvas size

Choose a tab and click **−** or **+** at the bottom of the window. Manual zoom runs from 50% to 300% in 10-point steps. Click the percentage to return to manual 100%. Each tab remembers your setting for the session, even when the teacher locks tab selection.

- **Whiteboard** starts in **Fit**. The percentage shows the current scale rounded to the nearest whole percent. Fit can go outside the manual range. Pressing **−** or **+** switches to the next manual step. Use the scroll bars to reach areas outside the window. Click **Fit** to see the entire page again.
- **Board size** changes the shared drawing area for the class. Changing the canvas dimensions can temporarily hide markings outside the new edges. Expanding the canvas shows them again.
- **Slides** fits the slide at 100%. The slide and all its markings zoom together. Zooming or resizing the window leaves the drawing coordinates and exported positions unchanged. The canvas-size selector applies only to the whiteboard.
- **Code** scales text and line numbers together. Copying or sharing code preserves the text.
- **Files** scales the file list, progress indicators and controls. File contents stay unchanged.

### Teacher (Host a Session)

1. Launch the application.
2. Select **Teacher** on the login screen.
3. Enter a port number (default: **5000**). The port must be unused and open on your firewall.
4. Click **Start session**.
5. Share the address and port in the lower left corner. If you have multiple adapters or a VPN, confirm the address for the classroom network with `ipconfig` on Windows or `ip addr` on Linux.

### Student (Join a Session)

1. Launch the application on the student's machine.
2. Select **Student** on the login screen.
3. Enter:
   - **Teacher's IP Address** — the local IP of the teacher's machine (e.g. `192.168.1.5`)
   - **Port** — must match the port the teacher started on (default: **5000**)
   - **Your Name** — a display name visible to the teacher. The names `Teacher` and `Teacher_PPT` are reserved and cannot be used.
4. Click **Join session**. If joining fails, correct the connection details and try again. The form keeps your entries.

---

## Project Structure

```
src/main/java/com/classroom/
│
├── Main.java                   Entry point — launches the JavaFX application
│
├── server/                     Teacher-side TCP server
│   ├── TeacherServer.java      Manages all connections, prioritized broadcast queues
│   └── ClientHandler.java      Per-student connection handler with its own send queue
│
├── client/                     Student-side TCP client
│   └── StudentClient.java      Connects to the teacher and receives incoming messages
│
├── ui/                         All JavaFX user interface classes
│   ├── LoginScreen.java        Role selection and connection screen
│   ├── AppTheme.java           Shared appearance controls and per-window themes
│   ├── Glyph.java              Vector icons
│   ├── Workspace.java          Role-based navigation, roster, address and zoom
│   ├── TeacherUI.java          Full teacher interface (whiteboard, PPT, code, files)
│   ├── StudentUI.java          Full student interface (view-only + file saving)
│   ├── DrawingTools.java       Shared drawing rail, swatches and bottom controls
│   ├── InkPalette.java         Grid and custom color entry
│   ├── InlineTextEditor.java   Live text entry on the board and slides
│   ├── ShapePicker.java        Selection of nested and overlapping objects
│   ├── ZoomBar.java            Per-tab zoom controls and code font sizing
│   ├── ZoomView.java           Board and slide fitting, scrolling and file view
│   ├── WhiteboardPages.java    Ordered teacher pages and per-page history
│   └── WhiteboardPane.java     Shared canvas component used by both teacher and student
│
├── model/                      Serializable data transfer objects
│   ├── Message.java            Envelope for all network communication (type + payload)
│   ├── MessageType.java        Enum of all message types (STROKE, SHAPE, FILE_CHUNK, etc.)
│   ├── StrokeData.java         Freehand stroke points, color, width
│   ├── ShapeData.java          Geometric shape definitions (rect, ellipse, line, etc.)
│   ├── SlideData.java          Rendered PPT slide as PNG byte array
│   ├── CodeData.java           Code snippet text payload
│   └── FileShareData.java      File transfer metadata and chunk payload
│
└── util/                       Shared utilities
    ├── NetworkUtil.java        ObjectStream helpers and deserialization security filter
    ├── InkPath.java            Shared curve geometry for live pen strokes and export
    ├── SharedFiles.java        Transfer validation, safe filenames and ZIP creation
    └── PptService.java         .pptx loading, slide rendering, and PPT export
```

---

## Known Limitations

- **LAN only** — There is no relay server, NAT traversal, or internet connectivity. All participants must be on the same local network.
- **No audio or video** — The app is text, drawing, and file based. Screen sharing and video conferencing are out of scope.
- **No persistent storage** — Save received files and export marked slides before leaving the session. Session state is discarded on exit.
- **Single active session** — The teacher application supports one session at a time. Restarting the app starts a fresh session with no prior state.
- **Students are receive-only** — Students cannot draw on the whiteboard or send content back to the teacher. All content flows from teacher to students.
