package modules.multiprogramming;

import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Line2D;
import java.awt.geom.RoundRectangle2D;
import java.util.*;
import java.util.List;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.JTableHeader;
import modules.common.FigmaModule;
import modules.common.TimeFormat;
import shared.Fonts;
import shared.Theme;

/**
 * MULTIPROGRAMMING  —  OWNER: Member 2
 *   [x] Beginner-friendly JOBS grid (J#, AT, BT) + auto-switches to vertical JTable at 8+ jobs
 *   [x] Dynamic job count: +1, +5, -1, user-specified [Count] [Set], and Paste / Bulk import
 *   [x] Event table matching class format: TIME, EVENT, NJ, %CPU/J, ET, HW/J, J#, TIMELEFT
 *   [x] %cpu/j = (1 - p^n) / n  (when p = 0%: 1 / n) and HW/J = ET * (%cpu/j)
 * CHECK:
 *   - Teacher example (AT 7.4..8.4, BT 0.4..0.1, 0% I/O wait): last job done at 9.1
 *   - 80% I/O wait example (10:00..10:31.6): last job done at 10:31.6
 */
public class MultiprogrammingModule extends FigmaModule {
    private static final long serialVersionUID = 1L;
    private static final double EPS = 1e-6;

    private final transient List<String[]> jobs = new ArrayList<>();
    { for (int i = 0; i < 5; i++) jobs.add(new String[]{"", ""}); }
    private final transient List<RoundField[]> jobFields = new ArrayList<>();
    private JTable jobTable;
    private DefaultTableModel jobTableModel;
    private RoundField ioWait, start, countField;
    private String ioWaitText = "", startText = "";
    private TimeFormat timeFormat = TimeFormat.MINUTES;
    private boolean hasRun = false;
    private final transient List<HistoryItem> history = new ArrayList<>();
    private final transient Deque<UndoState> undoStack = new ArrayDeque<>();
    private final transient Deque<UndoState> redoStack = new ArrayDeque<>();

    private record HistoryItem(String label, List<String[]> rows, String ioWait, String start, TimeFormat timeFormat) {}
    private record UndoState(List<String[]> rows, String ioWait, String start, TimeFormat timeFormat) {}

    @Override public String title()    { return "Multiprogramming"; }
    @Override public String subtitle() { return "Share the CPU between jobs in minutes, hours, or HH:MM and track remaining time."; }
    @Override protected void onUndoPressed() {
        if (undoStack.isEmpty()) { showToast(this, "Nothing to undo"); return; }
        saveFields();
        List<String[]> cur = new ArrayList<>();
        for (String[] j : jobs) cur.add(new String[]{j[0], j[1]});
        redoStack.push(new UndoState(cur, ioWaitText, startText, timeFormat));
        UndoState prev = undoStack.pop();
        String[][] arr = prev.rows().toArray(new String[0][]);
        hasRun = false;
        loadPreset(arr, prev.ioWait(), prev.start(), prev.timeFormat());
        showToast(this, "Undid · Ctrl+Y to redo");
    }

    @Override protected void onRedoPressed() {
        if (redoStack.isEmpty()) { showToast(this, "Nothing to redo"); return; }
        saveFields();
        List<String[]> cur = new ArrayList<>();
        for (String[] j : jobs) cur.add(new String[]{j[0], j[1]});
        undoStack.push(new UndoState(cur, ioWaitText, startText, timeFormat));
        UndoState next = redoStack.pop();
        String[][] arr = next.rows().toArray(new String[0][]);
        hasRun = false;
        loadPreset(arr, next.ioWait(), next.start(), next.timeFormat());
        showToast(this, "Redid change");
    }

    @Override protected String crumb() { return "MULTIPROGRAMMING"; }
    @Override protected String lead()  { return "Enter each job's arrival time (AT) and burst time (BT), then press RUN SIMULATION."; }
    @Override protected int inputsTop() { return 4; }

    // ============================ INPUTS ============================

    @Override protected void buildInputs(JPanel p) {
        saveFields();
        jobFields.clear();
        jobTable = null;
        jobTableModel = null;
        ioWait = null;
        start = null;
        countField = null;

        JComponent jobBox = jobBox(), settings = settings();
        JPanel grid = new JPanel(null) {
            private static final long serialVersionUID = 1L;
            private boolean assumedSide = true;
            private boolean side() { return getWidth() == 0 || getWidth() >= 700; }
            @Override public void doLayout() {
                Dimension j = jobBox.getPreferredSize(), s = settings.getPreferredSize();
                boolean side = side();
                if (side) {
                    int setW = Math.min(340, Math.max(250, (int) Math.round(getWidth() * 0.28)));
                    int jbW = Math.max(360, getWidth() - setW - 18);
                    jobBox.setBounds(0, 0, jbW, j.height);
                    settings.setBounds(jbW + 18, 0, getWidth() - jbW - 18, s.height);
                } else {
                    jobBox.setBounds(0, 0, getWidth(), j.height);
                    settings.setBounds(0, j.height + 14, getWidth(), s.height);
                }
                if (side != assumedSide) SwingUtilities.invokeLater(this::revalidate);
            }
            @Override public Dimension getPreferredSize() {
                Dimension j = jobBox.getPreferredSize(), s = settings.getPreferredSize();
                assumedSide = side();
                return new Dimension(300, assumedSide ? Math.max(j.height, s.height) : j.height + 14 + s.height);
            }
        };
        grid.setOpaque(false);
        grid.add(jobBox);
        grid.add(settings);
        grid.addComponentListener(new ComponentAdapter() {
            @Override public void componentResized(ComponentEvent e) { grid.revalidate(); }
        });
        p.add(grid, BorderLayout.CENTER);

        // Quick preset pills underneath
        JPanel tools = new JPanel();
        tools.setOpaque(false);
        tools.setLayout(new WrapLayout(FlowLayout.LEFT, 0, 6));   // wraps onto a 2nd line when narrow
        tools.setBorder(new EmptyBorder(10, 0, 0, 0));

        DashedPill teacherBtn = new DashedPill("Small sample (5)");
        teacherBtn.addActionListener(e -> {
            pushUndo();
            hasRun = false;
            TimeFormat targetFmt = timeFormat == TimeFormat.CLOCK ? TimeFormat.HOURS : timeFormat;
            loadPreset(new String[][]{{"7.4", "0.4"}, {"7.9", "0.6"}, {"8.1", "0.3"}, {"8.3", "0.2"}, {"8.4", "0.1"}},
                    "0", "7.4", targetFmt);
            showToast(this, "Loaded 5-job sample (" + targetFmt.label() + ") — press RUN SIMULATION");
        });

        DashedPill io80Btn = new DashedPill("Sample (80% I/O)");
        io80Btn.addActionListener(e -> {
            pushUndo();
            hasRun = false;
            loadPreset(new String[][]{{"10:00", "4"}, {"10:10", "3"}, {"10:15", "2"}, {"10:20", "2"}},
                    "80", "10:00", TimeFormat.CLOCK);
            showToast(this, "Loaded 80% I/O example (HH:MM) — press RUN SIMULATION");
        });

        DashedPill largeBtn = new DashedPill("Large sample (15)");
        largeBtn.addActionListener(e -> {
            pushUndo();
            hasRun = false;
            if (timeFormat == TimeFormat.CLOCK) {
                loadPreset(new String[][]{
                            {"08:00", "4"}, {"08:05", "3"}, {"08:10", "5"}, {"08:15", "2"}, {"08:20", "3.5"},
                            {"08:25", "2.5"}, {"08:30", "4"}, {"08:35", "1.5"}, {"08:40", "3"}, {"08:45", "2.5"},
                            {"08:50", "4"}, {"08:55", "2"}, {"09:00", "1.8"}, {"09:05", "2.6"}, {"09:10", "2"}
                    }, "0", "08:00", TimeFormat.CLOCK);
            } else {
                loadPreset(new String[][]{
                            {"0", "2.0"}, {"0.5", "1.5"}, {"1.0", "2.5"}, {"1.5", "1.0"}, {"2.0", "1.8"},
                            {"2.5", "1.2"}, {"3.0", "2.2"}, {"3.5", "0.8"}, {"4.0", "1.6"}, {"4.5", "1.4"},
                            {"5.0", "2.0"}, {"5.5", "1.1"}, {"6.0", "0.9"}, {"6.5", "1.3"}, {"7.0", "1.0"}
                    }, "0", "0", timeFormat);
            }
            showToast(this, "Loaded 15 jobs (" + timeFormat.label() + ") — press RUN SIMULATION");
        });

        DashedPill histBtn = new DashedPill("History");
        histBtn.addActionListener(e -> showHistoryMenu(histBtn));

        DashedPill undoBtn = new DashedPill("Undo");
        undoBtn.addActionListener(e -> onUndoPressed());

        DashedPill clearBtn = new DashedPill("Clear");
        clearBtn.addActionListener(e -> {
            pushUndo();
            hasRun = false;
            loadPreset(new String[][]{{"", ""}, {"", ""}, {"", ""}, {"", ""}, {"", ""}}, "", "", timeFormat);
            showToast(this, "Cleared · Ctrl+Z to undo");
        });

        DashedPill badBtn = new DashedPill("Invalid input test");
        badBtn.addActionListener(e -> {
            pushUndo();
            hasRun = true;
            loadPreset(new String[][]{{"7.4", "0.4"}, {"abc", "0.3"}, {"7.6", "-1"}, {"8.0", ""}}, "150", "", timeFormat);
            showToast(this, "Loaded bad input - the result card shows what to fix");
        });

        tools.add(teacherBtn);
        tools.add(Box.createHorizontalStrut(8));
        tools.add(io80Btn);
        tools.add(Box.createHorizontalStrut(8));
        tools.add(largeBtn);
        tools.add(Box.createHorizontalStrut(8));
        tools.add(badBtn);
        tools.add(Box.createHorizontalStrut(8));
        tools.add(histBtn);
        tools.add(Box.createHorizontalStrut(8));
        tools.add(undoBtn);
        tools.add(Box.createHorizontalStrut(8));
        tools.add(clearBtn);
        p.add(tools, BorderLayout.SOUTH);
    }

    private void pushUndo() {
        saveFields();
        List<String[]> copy = new ArrayList<>();
        for (String[] j : jobs) copy.add(new String[]{j[0], j[1]});
        undoStack.push(new UndoState(copy, ioWaitText, startText, timeFormat));
        redoStack.clear();
        if (undoStack.size() > 50) undoStack.removeLast();
    }

    private void loadPreset(String[][] data, String io, String st, TimeFormat fmt) {
        jobs.clear();
        for (String[] row : data) jobs.add(new String[]{row[0], row[1]});
        ioWaitText = io;
        startText = st;
        timeFormat = fmt != null ? fmt : TimeFormat.MINUTES;
        jobFields.clear();
        jobTable = null;
        jobTableModel = null;
        ioWait = null;
        start = null;
        rebuildInputs();
        markInputsDirty();
    }

    /** "JOBS" box: horizontal boxes for 1-7 jobs, compact scrollable JTable for 8+ jobs. */
    private JComponent jobBox() {
        Box12 b = new Box12(null);
        b.setLayout(new BoxLayout(b, BoxLayout.Y_AXIS));

        JPanel head = hRow();
        head.add(pixelText("JOBS", 7f, Theme.dark ? new Color(0xff8fd0) : Theme.pink(), 0f));
        head.add(Box.createHorizontalStrut(10));
        String unitNote = switch (timeFormat) {
            case HOURS -> "times in hours";
            case CLOCK -> "AT in HH:MM · BT in min (or HH:MM)";
            default -> "times in minutes";
        };
        head.add(body(jobs.size() + (jobs.size() == 1 ? " job" : " jobs") + " · " + unitNote, 11, Theme.muted()));
        b.add(head);
        b.add(Box.createVerticalStrut(6));

        boolean showDel = jobs.size() > 1;
        String[] cols = showDel ? new String[]{"J#", "AT", "BT", ""} : new String[]{"J#", "AT", "BT"};
        jobTableModel = new DefaultTableModel(cols, 0) {
            private static final long serialVersionUID = 1L;
            @Override public boolean isCellEditable(int row, int col) { return col == 1 || col == 2; }
        };
        for (int i = 0; i < jobs.size(); i++) {
            if (showDel) jobTableModel.addRow(new Object[]{"J" + (i + 1), jobs.get(i)[0], jobs.get(i)[1], "×"});
            else jobTableModel.addRow(new Object[]{"J" + (i + 1), jobs.get(i)[0], jobs.get(i)[1]});
        }
        jobTable = new JTable(jobTableModel) {
            private static final long serialVersionUID = 1L;
            @Override public void changeSelection(int row, int col, boolean toggle, boolean extend) {
                if (showDel && col == 3 && !toggle && !extend && getSelectedRowCount() > 1 && isRowSelected(row)) {
                    return;
                }
                super.changeSelection(row, col, toggle, extend);
            }
        };
        jobTable.setFont(Fonts.body(14f));
        jobTable.setRowHeight(34);
        jobTable.setRowMargin(2);
        jobTable.setIntercellSpacing(new Dimension(6, 2));
        jobTable.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        jobTable.setForeground(Theme.text());
        jobTable.setBackground(Theme.input());
        jobTable.setGridColor(Theme.line());
        jobTable.setShowGrid(true);
        jobTable.setSurrendersFocusOnKeystroke(true);
        jobTable.putClientProperty("terminateEditOnFocusLost", Boolean.TRUE);
        JTextField editorField = new JTextField();
        editorField.setFont(Fonts.body(14f));
        editorField.setHorizontalAlignment(SwingConstants.CENTER);
        editorField.addKeyListener(new KeyAdapter() {
            @Override public void keyPressed(KeyEvent e) {
                if (e.getKeyCode() == KeyEvent.VK_DELETE) {
                    if (jobTable != null && jobTable.getSelectedRowCount() > 1) {
                        if (jobTable.isEditing()) jobTable.getCellEditor().stopCellEditing();
                        clearSelectedCells();
                        e.consume();
                        return;
                    }
                    if (editorField.getSelectionStart() == editorField.getSelectionEnd()
                            && editorField.getCaretPosition() == editorField.getDocument().getLength()
                            && editorField.getDocument().getLength() > 0) {
                        editorField.setText("");
                        e.consume();
                    }
                }
            }
        });
        DefaultCellEditor excelEditor = new DefaultCellEditor(editorField) {
            private static final long serialVersionUID = 1L;
            @Override public boolean isCellEditable(java.util.EventObject anEvent) {
                if (anEvent instanceof java.awt.event.MouseEvent me && (me.isShiftDown() || me.isControlDown())) {
                    return false;
                }
                return super.isCellEditable(anEvent);
            }
            @Override public Component getTableCellEditorComponent(JTable tb, Object val, boolean isSel, int r, int c) {
                JTextField tf = (JTextField) super.getTableCellEditorComponent(tb, val, isSel, r, c);
                SwingUtilities.invokeLater(tf::selectAll);
                return tf;
            }
        };
        excelEditor.setClickCountToStart(1);
        jobTable.setDefaultEditor(Object.class, excelEditor);
        editorField.addActionListener(e -> SwingUtilities.invokeLater(() -> {
            if (jobTable != null && jobTable.getActionMap().get("excelNext") != null) {
                jobTable.getActionMap().get("excelNext").actionPerformed(null);
            }
        }));
        final int[] hoverRow = {-1};
        final int[] hoverCol = {-1};
        DefaultTableCellRenderer center = new DefaultTableCellRenderer() {
            private static final long serialVersionUID = 1L;
            @Override public Component getTableCellRendererComponent(JTable tb, Object v, boolean s, boolean f, int r, int c) {
                Component comp = super.getTableCellRendererComponent(tb, v, s, f, r, c);
                boolean isDel = showDel && c == 3;
                if (isDel && hoverRow[0] == r && hoverCol[0] == c) {
                    comp.setBackground(new Color(255, 79, 168, Theme.dark ? 85 : 55));
                } else if (!s) {
                    if (hoverRow[0] == r) {
                        comp.setBackground(Theme.dark ? new Color(255, 255, 255, 18) : new Color(255, 79, 168, 18));
                    } else {
                        comp.setBackground(r % 2 == 0 ? Theme.panel() : Theme.panel2());
                    }
                }
                comp.setForeground(isDel ? Theme.pink() : c == 0 ? Theme.muted() : Theme.text());
                if (comp instanceof JComponent jc) jc.setBorder(BorderFactory.createEmptyBorder(0, 10, 0, 10));
                return comp;
            }
        };
        center.setHorizontalAlignment(SwingConstants.CENTER);
        jobTable.setDefaultRenderer(Object.class, center);
        JTableHeader th = new JTableHeader(jobTable.getColumnModel()) {
            private static final long serialVersionUID = 1L;
            @Override public String getToolTipText(java.awt.event.MouseEvent e) {
                int col = columnAtPoint(e.getPoint());
                return switch (col) {
                    case 0 -> "Job identifier (J1..Jn)";
                    case 1 -> switch (timeFormat) {
                        case HOURS -> "Arrival Time in hours (e.g. 7.4, 8.1)";
                        case CLOCK -> "Arrival Time in HH:MM format (e.g. 10:00)";
                        default -> "Arrival Time in minutes (e.g. 0, 5, 7.4)";
                    };
                    case 2 -> switch (timeFormat) {
                        case HOURS -> "Burst Time — CPU time required in hours (e.g. 0.4)";
                        case CLOCK -> "Burst Time — CPU time in minutes (e.g. 4) or HH:MM (e.g. 0:04)";
                        default -> "Burst Time — CPU time required in minutes (e.g. 4, 0.4)";
                    };
                    case 3 -> showDel ? "Click × on a row to delete it" : null;
                    default -> null;
                };
            }
        };
        jobTable.setTableHeader(th);
        ToolTipManager.sharedInstance().registerComponent(th);
        th.setFont(Fonts.label(10f));
        th.setPreferredSize(new Dimension(th.getPreferredSize().width, 32));
        th.setBackground(Theme.panel2());
        th.setForeground(Theme.muted());
        jobTable.getColumnModel().getColumn(0).setPreferredWidth(70);
        jobTable.getColumnModel().getColumn(1).setPreferredWidth(185);
        jobTable.getColumnModel().getColumn(2).setPreferredWidth(185);
        jobTable.addMouseMotionListener(new java.awt.event.MouseMotionAdapter() {
            @Override public void mouseMoved(java.awt.event.MouseEvent e) {
                int r = jobTable.rowAtPoint(e.getPoint()), c = jobTable.columnAtPoint(e.getPoint());
                if (r != hoverRow[0] || c != hoverCol[0]) {
                    hoverRow[0] = r; hoverCol[0] = c;
                    jobTable.setCursor(showDel && c == 3
                            ? Cursor.getPredefinedCursor(Cursor.HAND_CURSOR) : Cursor.getDefaultCursor());
                    jobTable.repaint();
                }
            }
        });
        if (showDel) {
            jobTable.getColumnModel().getColumn(3).setPreferredWidth(40);
            jobTable.getColumnModel().getColumn(3).setMaxWidth(46);
            jobTable.addMouseListener(new java.awt.event.MouseAdapter() {
                @Override public void mouseExited(java.awt.event.MouseEvent e) {
                    hoverRow[0] = -1; hoverCol[0] = -1;
                    jobTable.setCursor(Cursor.getDefaultCursor());
                    jobTable.repaint();
                }
                @Override public void mouseClicked(java.awt.event.MouseEvent e) {
                    int col = jobTable.columnAtPoint(e.getPoint());
                    int row = jobTable.rowAtPoint(e.getPoint());
                    if (col == 3 && row >= 0 && row < jobs.size() && jobs.size() > 1) {
                        if (jobTable.getSelectedRowCount() > 1) {
                            removeSelectedJobs();
                            return;
                        }
                        saveFields();
                        pushUndo();
                        jobs.remove(row);
                        jobTable = null;
                        jobTableModel = null;
                        rebuildInputs();
                        markInputsDirty();
                        showToast(MultiprogrammingModule.this, "Removed J" + (row + 1) + " · Ctrl+Z to undo");
                    }
                }
            });
        }
        jobTable.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
                .put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, java.awt.event.InputEvent.CTRL_DOWN_MASK), "runSim");
        jobTable.getActionMap().put("runSim", new AbstractAction() {
            private static final long serialVersionUID = 1L;
            @Override public void actionPerformed(java.awt.event.ActionEvent e) { onRunPressed(); }
        });

        jobTable.getInputMap(JComponent.WHEN_FOCUSED)
                .put(KeyStroke.getKeyStroke(KeyEvent.VK_DELETE, 0), "clearCells");
        jobTable.getActionMap().put("clearCells", new AbstractAction() {
            private static final long serialVersionUID = 1L;
            @Override public void actionPerformed(java.awt.event.ActionEvent e) { clearSelectedCells(); }
        });
        jobTable.getInputMap(JComponent.WHEN_FOCUSED)
                .put(KeyStroke.getKeyStroke(KeyEvent.VK_C, java.awt.event.InputEvent.CTRL_DOWN_MASK), "copyExcel");
        jobTable.getActionMap().put("copyExcel", new AbstractAction() {
            private static final long serialVersionUID = 1L;
            @Override public void actionPerformed(java.awt.event.ActionEvent e) { copySelectedJobs(); }
        });
        jobTable.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
                .put(KeyStroke.getKeyStroke(KeyEvent.VK_V, java.awt.event.InputEvent.CTRL_DOWN_MASK), "pasteExcel");
        jobTable.getActionMap().put("pasteExcel", new AbstractAction() {
            private static final long serialVersionUID = 1L;
            @Override public void actionPerformed(java.awt.event.ActionEvent e) { pasteJobsFromClipboard(); }
        });
        jobTable.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
                .put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "excelNext");
        jobTable.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
                .put(KeyStroke.getKeyStroke(KeyEvent.VK_TAB, 0), "excelNext");
        jobTable.getActionMap().put("excelNext", new AbstractAction() {
            private static final long serialVersionUID = 1L;
            @Override public void actionPerformed(java.awt.event.ActionEvent e) {
                int r = jobTable.getSelectedRow(), c = jobTable.getSelectedColumn();
                if (jobTable.isEditing()) jobTable.getCellEditor().stopCellEditing();
                if (r < 0) r = 0;
                if (c < 1) c = 1;
                if (c < 2) {
                    jobTable.changeSelection(r, 2, false, false);
                } else if (r + 1 < jobs.size()) {
                    jobTable.changeSelection(r + 1, 1, false, false);
                } else {
                    resizeJobs(jobs.size() + 1);
                    SwingUtilities.invokeLater(() -> {
                        if (jobTable != null && jobTable.getRowCount() > 0) {
                            jobTable.changeSelection(jobTable.getRowCount() - 1, 1, false, false);
                            jobTable.requestFocusInWindow();
                        }
                    });
                }
            }
        });

        JScrollPane sp = new JScrollPane(jobTable);
        sp.setAlignmentX(LEFT_ALIGNMENT);
        sp.setBorder(BorderFactory.createLineBorder(Theme.inputLine(), 1));
        sp.getVerticalScrollBar().setUnitIncrement(28);
        int h = Math.min(260, jobTable.getTableHeader().getPreferredSize().height + jobTable.getRowHeight() * jobs.size() + 4);
        sp.setPreferredSize(new Dimension(560, h));
        sp.setMaximumSize(new Dimension(Integer.MAX_VALUE, h));
        jobTable.setFillsViewportHeight(true);
        sp.getViewport().setBackground(Theme.panel());
        styleScrollPane(sp);
        b.add(sp);
        b.add(Box.createVerticalStrut(8));

        // Controls row: +1, +5, -1, [Count] [Set], Paste / Bulk (wraps cleanly)
        JPanel foot1 = new JPanel(new WrapLayout(FlowLayout.LEFT, 6, 4));
        foot1.setOpaque(false);
        foot1.setAlignmentX(LEFT_ALIGNMENT);
        DashedPill add1 = new DashedPill("+1");
        add1.addActionListener(e -> resizeJobs(jobs.size() + 1));
        DashedPill add5 = new DashedPill("+5");
        add5.addActionListener(e -> resizeJobs(jobs.size() + 5));
        foot1.add(add1);
        foot1.add(add5);
        if (jobs.size() > 1) {
            DashedPill rem = new DashedPill("−1");
            rem.addActionListener(e -> resizeJobs(jobs.size() - 1));
            foot1.add(rem);
        }
        countField = new RoundField(String.valueOf(jobs.size()), 6, 48, 28);
        countField.addActionListener(e -> applyCustomCount());
        DashedPill setBtn = new DashedPill("Set");
        setBtn.addActionListener(e -> applyCustomCount());
        DashedPill pasteBtn = new DashedPill("Paste / Bulk");
        pasteBtn.addActionListener(e -> openBulkDialog());

        foot1.add(countField);
        foot1.add(setBtn);
        foot1.add(pasteBtn);
        b.add(foot1);

        b.add(Box.createVerticalStrut(10));
        b.add(shortcutHints("AT = arrival time  ·  BT = burst time", true));
        return b;
    }

    private void resizeJobs(int targetCount) {
        pushUndo();
        int clamped = clampRows(targetCount, "jobs");
        while (jobs.size() < clamped) jobs.add(new String[]{"", ""});
        while (jobs.size() > clamped) jobs.remove(jobs.size() - 1);
        hasRun = false;
        rebuildInputs();
        markInputsDirty();
    }

    private void copySelectedJobs() {
        if (jobTable == null) return;
        saveFields();
        int[] sel = jobTable.getSelectedRows();
        if (sel.length == 0) {
            sel = new int[jobs.size()];
            for (int i = 0; i < jobs.size(); i++) sel[i] = i;
        }
        StringBuilder sb = new StringBuilder();
        for (int r : sel) {
            if (r < 0 || r >= jobs.size()) continue;
            sb.append(jobs.get(r)[0]).append('\t').append(jobs.get(r)[1]).append('\n');
        }
        Toolkit.getDefaultToolkit().getSystemClipboard()
                .setContents(new StringSelection(sb.toString()), null);
        showToast(jobTable, "Copied " + sel.length + " job" + (sel.length == 1 ? "" : "s") + " (Ctrl+V in Excel)");
    }

    private void clearSelectedCells() {
        if (jobTable == null) return;
        if (jobTable.isEditing()) jobTable.getCellEditor().stopCellEditing();
        int[] selRows = jobTable.getSelectedRows();
        if (selRows.length == 0) return;

        boolean wholeRows = selRows.length > 1;
        int selCol = jobTable.getSelectedColumn();
        if (!wholeRows && selCol != 1 && selCol != 2) wholeRows = true;

        pushUndo();
        int cleared = 0;
        for (int r : selRows) {
            if (r < 0 || r >= jobs.size()) continue;
            if (wholeRows) {
                for (int c = 1; c <= 2; c++) {
                    jobTableModel.setValueAt("", r, c);
                    jobs.get(r)[c - 1] = "";
                    cleared++;
                }
            } else {
                jobTableModel.setValueAt("", r, selCol);
                jobs.get(r)[selCol - 1] = "";
                cleared++;
            }
        }
        if (cleared > 0) {
            markInputsDirty();
            showToast(jobTable, selRows.length > 1
                    ? "Cleared " + selRows.length + " rows · Ctrl+Z to undo"
                    : (wholeRows ? "Cleared J" + (selRows[0] + 1) + " · Ctrl+Z to undo" : "Cleared cell"));
        }
    }

    private void pasteJobsFromClipboard() {
        try {
            String clip = (String) Toolkit.getDefaultToolkit().getSystemClipboard()
                    .getData(java.awt.datatransfer.DataFlavor.stringFlavor);
            if (clip == null || clip.isBlank()) return;
            java.util.List<String[]> parsed = new java.util.ArrayList<>();
            boolean firstLine = true;
            for (String line : clip.split("\\R")) {
                String t = line.trim();
                if (t.isEmpty()) continue;
                if (firstLine && !t.matches(".*\\d.*")) { firstLine = false; continue; }
                firstLine = false;
                String norm = t.replaceAll("(?<=\\d),(?=\\d{3}(\\D|$))", "");
                String[] parts = norm.contains("\t") ? norm.split("\\t+") : norm.split("[\\t,;\\s]+");
                int skip = (parts.length >= 3 && !parts[0].trim().matches("-?(\\.\\d+|\\d+([.,]\\d+)?)") && !parts[0].trim().contains(":")) ? 1 : 0;
                if (parts.length - skip < 2) continue;
                String a = parts[skip].trim(), b = parts[skip + 1].trim();
                if (a.matches("-?\\d+,\\d{1,2}")) a = a.replace(',', '.');
                if (b.matches("-?\\d+,\\d{1,2}")) b = b.replace(',', '.');
                parsed.add(new String[]{a, b});
            }
            if (!parsed.isEmpty()) {
                pushUndo();
                jobs.clear();
                jobs.addAll(parsed);
                jobTable = null;
                jobTableModel = null;
                hasRun = false;
                rebuildInputs();
                showToast(this, "Pasted " + parsed.size() + " job(s) from clipboard!");
            }
        } catch (Exception ignored) {}
    }

    private void removeSelectedJobs() {
        if (jobTable == null || jobs.size() <= 1) return;
        int[] sel = jobTable.getSelectedRows();
        if (sel.length == 0) {
            showToast(jobTable, "Select row(s) first (Ctrl/Shift+Click) to remove");
            return;
        }
        if (sel.length >= jobs.size()) {
            showToast(jobTable, "At least 1 job must remain");
            return;
        }
        saveFields();
        pushUndo();
        java.util.Set<Integer> drop = new java.util.HashSet<>();
        for (int r : sel) drop.add(r);
        java.util.List<String[]> next = new java.util.ArrayList<>();
        for (int i = 0; i < jobs.size(); i++) {
            if (!drop.contains(i)) next.add(jobs.get(i));
        }
        jobs.clear();
        jobs.addAll(next);
        jobTable = null;
        jobTableModel = null;
        rebuildInputs();
        showToast(this, "Removed " + sel.length + " job" + (sel.length == 1 ? "" : "s"));
    }

    private void applyCustomCount() {
        if (countField == null) return;
        try {
            int n = Integer.parseInt(countField.getText().trim());
            if (n >= 1) { resizeJobs(n); return; }
        } catch (NumberFormatException ignored) {}
        countField.setText(String.valueOf(jobs.size()));
        showToast(this, "Enter a job count of 1 or more");
    }

    private void openBulkDialog() {
        JTextArea area = new JTextArea(10, 28);
        area.setFont(Fonts.body(14f));
        StringBuilder existing = new StringBuilder();
        saveFields();
        for (String[] j : jobs) {
            if (!j[0].isEmpty() || !j[1].isEmpty()) {
                existing.append(j[0]).append(", ").append(j[1]).append("\n");
            }
        }
        area.setText(existing.toString());
        JPanel panel = new JPanel(new BorderLayout(0, 6));
        panel.add(new JLabel("Paste one job per line (AT, BT or AT  BT from Excel):"), BorderLayout.NORTH);
        panel.add(new JScrollPane(area), BorderLayout.CENTER);
        int ok = JOptionPane.showConfirmDialog(this, panel, "Bulk Paste Jobs",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        if (ok != JOptionPane.OK_OPTION) return;

        List<String[]> parsed = new ArrayList<>();
        for (String line : area.getText().split("\\R")) {
            String t = line.trim();
            if (t.isEmpty()) continue;
            String[] parts = t.split("[\\t,;\\s]+");
            if (parts.length >= 3) parsed.add(new String[]{parts[1].trim(), parts[2].trim()});
            else if (parts.length == 2) parsed.add(new String[]{parts[0].trim(), parts[1].trim()});
        }
        if (!parsed.isEmpty()) {
            pushUndo();
            jobs.clear();
            jobs.addAll(parsed);
            jobFields.clear();
            jobTable = null;
            jobTableModel = null;
            hasRun = false;
            rebuildInputs();
            rerun();
            showToast(this, "Imported " + parsed.size() + " jobs — press RUN SIMULATION");
        }
    }

    /** Right-hand settings column: Time format, I/O wait % and Start time. */
    private JComponent settings() {
        JPanel s = new JPanel();
        s.setOpaque(false);
        s.setLayout(new BoxLayout(s, BoxLayout.Y_AXIS));

        String fmtHint = switch (timeFormat) {
            case HOURS -> "e.g. AT = 7.4, BT = 0.4 (hr)";
            case CLOCK -> "e.g. AT = 10:00, BT = 4 or 0:04";
            default -> "e.g. AT = 0, BT = 4 (min)";
        };
        Dropdown fmtDrop = new Dropdown(timeFormat.label(), TimeFormat.labels(), pick -> {
            TimeFormat next = TimeFormat.fromLabel(pick);
            if (next != timeFormat) {
                pushUndo();
                timeFormat = next;
                hasRun = false;
                rebuildInputs();
                markInputsDirty();
                showToast(this, "Switched to " + timeFormat.label());
            }
        });

        ioWait = new RoundField(ioWaitText);
        ioWait.addActionListener(e -> onRunPressed());
        start = new RoundField(startText);
        start.addActionListener(e -> onRunPressed());

        String startHint = switch (timeFormat) {
            case HOURS -> "auto from first AT if blank (hr)";
            case CLOCK -> "auto from first AT if blank (HH:MM)";
            default -> "auto from first AT if blank (min)";
        };

        s.add(labeled("Time format", fmtDrop, fmtHint));
        s.add(Box.createVerticalStrut(10));
        s.add(labeled("I/O wait %", ioWait, "0% = pure CPU (default)"));
        s.add(Box.createVerticalStrut(10));
        s.add(labeled("Start time", start, startHint));
        return s;
    }

    private void saveFields() {
        if (ioWait != null) ioWaitText = ioWait.getText();
        if (start != null) startText = start.getText();
        if (jobTable != null && jobTableModel != null) {
            if (jobTable.isEditing()) jobTable.getCellEditor().stopCellEditing();
            for (int i = 0; i < Math.min(jobs.size(), jobTableModel.getRowCount()); i++) {
                Object a = jobTableModel.getValueAt(i, 1);
                Object b = jobTableModel.getValueAt(i, 2);
                jobs.get(i)[0] = a == null ? "" : a.toString().trim();
                jobs.get(i)[1] = b == null ? "" : b.toString().trim();
            }
            return;
        }
        if (jobFields.size() != jobs.size()) return;
        for (int i = 0; i < jobs.size(); i++) {
            for (int c = 0; c < 2; c++) jobs.get(i)[c] = jobFields.get(i)[c].getText().trim();
        }
    }

    private static JPanel hRow() {
        JPanel r = new JPanel();
        r.setOpaque(false);
        r.setLayout(new BoxLayout(r, BoxLayout.X_AXIS));
        r.setAlignmentX(LEFT_ALIGNMENT);
        return r;
    }

    private static JLabel cell(String s, int w, int h, Color c) {
        JLabel l = new JLabel(s, SwingConstants.CENTER);
        l.setFont(Fonts.label(9f));
        l.setForeground(c);
        Dimension d = new Dimension(w, h);
        l.setPreferredSize(d);
        l.setMinimumSize(d);
        l.setMaximumSize(d);
        return l;
    }

    // ============================ RESULTS ============================

    @Override protected void onRunPressed() {
        hasRun = true;
        super.onRunPressed();
    }

    @Override protected void runSimulation(JPanel r) {
        saveFields();
        clearInvalidMarks();
        r.add(pixelText("SIMULATION OUTPUT · MULTIPROGRAMMING", 7f, Theme.dark ? Theme.cyan() : Theme.text(), 0f));
        r.add(Box.createVerticalStrut(12));
        r.add(new FormulaStrip("%CPU/J = (1 − p^NJ) ÷ NJ   ·   HW/J = ET × (%CPU/J)"));
        r.add(Box.createVerticalStrut(14));

        boolean allEmpty = ioWaitText.trim().isEmpty() && startText.trim().isEmpty()
                && jobs.stream().allMatch(j -> j[0].isEmpty() && j[1].isEmpty());
        if (allEmpty) {
            r.add(Notice.prompt("Type AT and BT for each job in the JOBS box above, or click a sample preset."));
            return;
        }
        if (!hasRun) {
            r.add(Notice.prompt("Inputs ready — press RUN SIMULATION (or Enter) to trace the jobs."));
            return;
        }

        TimeFormat tf = timeFormat;
        String u = tf.durationUnit();
        double p = 0, startMin = 0, parsedStart = 0;
        String startRaw = startText.trim();
        boolean bad = false;
        List<String> problems = new ArrayList<>();
        boolean startOk = true;
        try {
            parsedStart = startRaw.isEmpty() ? 0.0 : tf.parseTimestamp(startRaw, "Start time");
        } catch (IllegalArgumentException e) {
            if (start != null) start.setInvalid(true); bad = true; startOk = false;
            problems.add(e.getMessage());
        }
        try {
            p = parseIoWait(ioWaitText);
        } catch (IllegalArgumentException e) {
            if (ioWait != null) ioWait.setInvalid(true); bad = true;
            problems.add("the I/O wait (\"" + ioWaitText.trim() + "\") must be a number from 0% to 99.9%");
        }

        List<Job> jobList = null;
        {   // check the jobs even when another field is wrong, so every problem shows at once
            boolean startGiven = !startRaw.isEmpty() && startOk;
            try {
                jobList = parseJobRows(jobs, parsedStart, tf, startGiven);
                if (startRaw.isEmpty()) {
                    double earliest = jobList.get(0).arrivalMin;
                    for (Job j : jobList) earliest = Math.min(earliest, j.arrivalMin);
                    startMin = earliest;
                } else {
                    startMin = parsedStart;
                }
            } catch (IllegalArgumentException e) {
                markInvalidJobFields(parsedStart, tf, startGiven);
                bad = true;
                problems.add(jobProblem(e.getMessage()));
            }
        }
        if (bad) {
            r.add(new Notice(false, "Input check", problems.isEmpty() ? "check the highlighted fields" : problems.get(0)));
            for (int i = 1; i < problems.size(); i++) { r.add(Box.createVerticalStrut(6)); r.add(new Notice(false, "Also", problems.get(i))); }
            r.add(Box.createVerticalStrut(6));
            String rule = switch (tf) {
                case HOURS -> "Rule: every job needs AT (hours, not before Start time) and BT > 0 (hours); I/O wait is 0% to 99.9%.";
                case CLOCK -> "Rule: every job needs AT in HH:MM (not before Start time) and BT > 0 min (or HH:MM); I/O wait is 0% to 99.9%.";
                default -> "Rule: every job needs AT (minutes, not before Start time) and BT > 0 (minutes); I/O wait is 0% to 99.9%.";
            };
            r.add(body(rule, 12, Theme.muted()));
            return;
        }

        Result res = simulate(jobList, p, startMin);
        recordHistory(String.format("%d jobs · %.0f%% I/O · %s · done %s",
                jobList.size(), p * 100, tf.label(), formatTime(res.endTime, tf)));
        double totalCpu = 0;
        for (Job j : jobList) totalCpu += j.cpuMin;

        // 1) Summary cards
        Row cards = new Row(new GridLayout(1, 3, 12, 0));
        cards.add(new SummaryCard("START TIME", formatTime(startMin, tf),
                jobList.size() + " jobs · " + String.format("%.0f%% I/O wait", p * 100), false));
        cards.add(new SummaryCard("LAST JOB DONE", formatTime(res.endTime, tf),
                "all jobs finished", true));
        cards.add(new SummaryCard("TOTAL ELAPSED", String.format("%.3f %s", res.endTime - startMin, u),
                String.format("%.3f %s BT total", totalCpu, u), false));
        r.add(cards);
        r.add(Box.createVerticalStrut(14));

        // 2) Main 8-column event table + CPU utilization timeline (collapsible + hover-synced)
        MultiTable table = new MultiTable(res.rows, tf);
        MultiTimeline timeline = new MultiTimeline(res.slices, tf);
        table.onHoverRow(rowIdx -> timeline.setHighlightedSlice(rowIdx));
        timeline.onHoverSlice(sliceIdx -> table.setHighlightedRow(sliceIdx));

        r.add(collapsibleSection("EXECUTION TRACE TABLE (" + res.rows.size() + " EVENTS)", cappedScroll(table, 420)));
        r.add(Box.createVerticalStrut(14));

        JPanel tlBox = new JPanel();
        tlBox.setOpaque(false);
        tlBox.setLayout(new BoxLayout(tlBox, BoxLayout.Y_AXIS));
        JPanel playBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        playBar.setOpaque(false);
        playBar.setAlignmentX(LEFT_ALIGNMENT);
        DashedPill playBtn = new DashedPill("Play >");
        playBtn.addActionListener(e -> timeline.play());
        playBar.add(playBtn);
        tlBox.add(playBar);
        tlBox.add(Box.createVerticalStrut(6));
        tlBox.add(timeline);

        r.add(collapsibleSection("CPU UTILIZATION TIMELINE", tlBox));
        r.add(Box.createVerticalStrut(14));

        // 4) Per-job completion summary table
        String[][] summary = new String[jobList.size()][];
        for (int i = 0; i < jobList.size(); i++) {
            Job j = jobList.get(i);
            double fin = res.finishTime.get(j.order);
            summary[i] = new String[]{
                    j.id,
                    formatTime(j.arrivalMin, tf),
                    String.format("%.2f %s", j.cpuMin, u),
                    formatTime(fin, tf),
                    String.format("%.2f %s", fin - j.arrivalMin, u)
            };
        }
        r.add(collapsibleSection("JOB COMPLETION SUMMARY", cappedScroll(new JobSummaryTable(summary), 320)));
        r.add(explainSection(explainNotes(p, tf), explain(res, p, startMin, tf),
                "Last job done at " + formatTime(res.endTime, tf)));

        r.add(Box.createVerticalStrut(10));
        StringBuilder sbCopy = new StringBuilder();
        sbCopy.append(String.format("Multiprogramming (%d jobs, %.0f%% I/O wait, %s, start %s)%n",
                jobList.size(), p * 100, tf.label(), formatTime(startMin, tf)));
        sbCopy.append("Last job done: ").append(formatTime(res.endTime, tf)).append("\n");
        for (String[] row : summary) sbCopy.append(String.join(" | ", row)).append("\n");
        final String copyStr = sbCopy.toString();
        DashedPill copyBtn = new DashedPill("Copy summary");
        copyBtn.addActionListener(e -> {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(copyStr), null);
            showToast(this, "Copied summary to clipboard!");
        });
        r.add(copyBtn);
    }

    private void clearInvalidMarks() {
        if (ioWait != null) ioWait.setInvalid(false);
        if (start != null) start.setInvalid(false);
        for (RoundField[] pair : jobFields) { pair[0].setInvalid(false); pair[1].setInvalid(false); }
    }

    private void markInvalidJobFields(double startMin, TimeFormat tf, boolean hasExplicitStart) {
        for (int i = 0; i < Math.min(jobs.size(), jobFields.size()); i++) {
            String at = jobs.get(i)[0].trim(), bt = jobs.get(i)[1].trim();
            if (at.isEmpty() && bt.isEmpty()) continue;
            try {
                double arr = tf.parseTimestamp(at, "AT");
                if (hasExplicitStart && arr + EPS < startMin) throw new IllegalArgumentException();
            } catch (IllegalArgumentException e) { jobFields.get(i)[0].setInvalid(true); }
            try {
                tf.parseDuration(bt, "BT");
            } catch (IllegalArgumentException e) { jobFields.get(i)[1].setInvalid(true); }
        }
    }

    private void recordHistory(String label) {
        List<String[]> copy = new ArrayList<>();
        for (String[] j : jobs) copy.add(new String[]{j[0], j[1]});
        HistoryItem item = new HistoryItem(label, copy, ioWaitText.trim(), startText.trim(), timeFormat);
        history.removeIf(h -> h.label.equals(item.label) && h.rows.size() == item.rows.size());
        history.add(0, item);
        if (history.size() > 6) history.remove(history.size() - 1);
    }

    private void showHistoryMenu(JComponent invoker) {
        if (history.isEmpty()) {
            showToast(this, "No recent runs yet");
            return;
        }
        JPopupMenu menu = new JPopupMenu();
        menu.setBorder(BorderFactory.createLineBorder(Theme.inputLine(), 1));
        for (HistoryItem item : history) {
            JMenuItem mi = new JMenuItem(item.label);
            mi.setFont(Fonts.body(13f));
            mi.setBackground(Theme.input());
            mi.setForeground(Theme.text());
            mi.setBorder(new EmptyBorder(6, 12, 6, 14));
            mi.addActionListener(e -> {
                String[][] arr = item.rows.toArray(new String[0][]);
                hasRun = false;
                loadPreset(arr, item.ioWait, item.start, item.timeFormat);
                showToast(this, "Restored from history — press RUN SIMULATION");
            });
            menu.add(mi);
        }
        if (invoker.isShowing()) menu.show(invoker, 0, invoker.getHeight());
    }

    private static JComponent cappedScroll(JComponent comp, int maxH) {
        Dimension d = comp.getPreferredSize();
        if (d.height <= maxH) return comp;
        JScrollPane sp = new JScrollPane(comp, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER) {
            private static final long serialVersionUID = 1L;
            @Override public Dimension getPreferredSize() { return new Dimension(d.width, maxH); }
            @Override public Dimension getMaximumSize()   { return new Dimension(Integer.MAX_VALUE, maxH); }
        };
        sp.setAlignmentX(LEFT_ALIGNMENT);
        sp.setBorder(null);
        sp.setOpaque(false);
        sp.getViewport().setOpaque(false);
        sp.getVerticalScrollBar().setUnitIncrement(20);
        styleScrollPane(sp);
        return sp;
    }

    // ============================ PARSING & FORMATTING ============================

    static double parseIoWait(String s) {
        String trimmed = s.trim();
        if (trimmed.isEmpty()) return 0.0;
        boolean hasPct = trimmed.endsWith("%");
        if (hasPct) trimmed = trimmed.substring(0, trimmed.length() - 1).trim();
        double val = Double.parseDouble(trimmed);
        if (!Double.isFinite(val)) throw new IllegalArgumentException("ioWait not finite");
        double p = (hasPct || val > 1.0) ? val / 100.0 : val;
        if (p < 0 || p >= 1.0) throw new IllegalArgumentException("ioWait out of range");
        return p;
    }

    /** Turns parseJobRows' short error into a sentence for the Input check notice. */
    private static String jobProblem(String msg) {
        if (msg == null) return "a job has a value that is not valid";
        if (msg.startsWith("incomplete job ")) return "job " + msg.substring(15) + " is missing its AT or BT";
        if (msg.equals("empty jobs")) return "there are no jobs - type AT and BT for at least one job";
        return msg;
    }

    static List<Job> parseJobRows(List<String[]> rows, double startMin, TimeFormat tf, boolean hasExplicitStart) {
        List<Job> list = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            String atStr = rows.get(i)[0].trim();
            String btStr = rows.get(i)[1].trim();
            if (atStr.isEmpty() && btStr.isEmpty()) continue;
            if (atStr.isEmpty() || btStr.isEmpty()) throw new IllegalArgumentException("incomplete job J" + (i + 1));
            double arrival = tf.parseTimestamp(atStr, "AT of J" + (i + 1));
            double cpu = tf.parseDuration(btStr, "BT of J" + (i + 1));
            if (hasExplicitStart && arrival + EPS < startMin) {
                throw new IllegalArgumentException("AT of J" + (i + 1) + " (" + atStr + ") is before the start time (" + tf.formatTimestamp(startMin) + ")");
            }
            list.add(new Job("J" + (i + 1), arrival, cpu, list.size()));
        }
        if (list.isEmpty()) throw new IllegalArgumentException("empty jobs");
        return list;
    }

    static String formatTime(double value, TimeFormat tf) {
        return tf.formatTimestamp(value);
    }

    private static String fmtRate(double v) {
        if (Math.abs(v) < 1e-7) return "0";
        if (Math.abs(v - 1.0) < 1e-7) return "1";
        String s = String.format("%.4f", v);
        while (s.contains(".") && (s.endsWith("0") || s.endsWith("."))) {
            if (s.endsWith(".")) { s = s.substring(0, s.length() - 1); break; }
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    // ============================ SIMULATION ============================

    static final class Job {
        final String id;
        final double arrivalMin, cpuMin;
        final int order;

        Job(String id, double arrivalMin, double cpuMin, int order) {
            this.id = id;
            this.arrivalMin = arrivalMin;
            this.cpuMin = cpuMin;
            this.order = order;
        }
    }

    static final class JobState {
        final String id;
        final double timeLeft;
        final boolean finishedNow;

        JobState(String id, double timeLeft, boolean finishedNow) {
            this.id = id;
            this.timeLeft = timeLeft;
            this.finishedNow = finishedNow;
        }
    }

    static final class EventRow {
        final double time, rate, et, hw;
        final String event;
        final int nj;
        final List<JobState> states;
        final boolean allDone;

        EventRow(double time, String event, int nj, double rate, double et, double hw,
                 List<JobState> states, boolean allDone) {
            this.time = time;
            this.event = event;
            this.nj = nj;
            this.rate = rate;
            this.et = et;
            this.hw = hw;
            this.states = states;
            this.allDone = allDone;
        }
    }

    static final class TimelineSlice {
        final double from, to, cpuUtil;
        final int nj;

        TimelineSlice(double from, double to, int nj, double cpuUtil) {
            this.from = from;
            this.to = to;
            this.nj = nj;
            this.cpuUtil = cpuUtil;
        }
    }

    static final class Result {
        final List<EventRow> rows = new ArrayList<>();
        final List<TimelineSlice> slices = new ArrayList<>();
        final Map<Integer, Double> finishTime = new HashMap<>();
        double endTime;
    }

    /** The "how to read" lines: what %CPU/J, ET and HW/J mean. */
    static List<String> explainNotes(double p, TimeFormat tf) {
        List<String> out = new ArrayList<>();
        out.add(String.format("CPU share per job:  %%CPU/J = (1 − p^n) ÷ n,  where n = jobs in memory and p = I/O wait = %.0f%%%s.",
                p * 100, p == 0 ? "  (so with p = 0, %CPU/J = 1 ÷ n)" : ""));
        out.add("Work done in an interval:  HW/J = ET × %CPU/J,  where ET = elapsed time (" + tf.durationUnit() + ") since the last event.");
        out.add("A job finishes when the work it has received adds up to its BT (burst time in " + tf.durationUnit() + ").");
        return out;
    }

    /** One line per event: how many jobs share the CPU, the share each gets, the work done, and what happened. */
    static List<String> explain(Result res, double p, double startMin, TimeFormat tf) {
        List<String> out = new ArrayList<>();
        double prev = startMin;
        for (EventRow row : res.rows) {
            if (row.nj == 0) { out.add(formatTime(row.time, tf) + ": " + eventInWords(row.event) + "."); prev = row.time; continue; }
            out.add(String.format("%s → %s: %d job%s running  ·  %%CPU/J = %s  ·  ET = %s %s  ·  HW/J = %s × %s = %s   →   %s.",
                    formatTime(prev, tf), formatTime(row.time, tf), row.nj, row.nj == 1 ? "" : "s",
                    fmtRate(row.rate), fmtRate(row.et), tf.durationUnit(), fmtRate(row.et), fmtRate(row.rate), fmtRate(row.hw),
                    eventInWords(row.event)));
            prev = row.time;
        }
        return out;
    }

    /** "J1, J2 t · J3 a/s" (the table's short form) → "J1, J2 finish, J3 arrives and starts". */
    static String eventInWords(String ev) {
        List<String> parts = new ArrayList<>();
        for (String part : ev.split(" · ")) {
            boolean many = part.contains(",");
            if (part.endsWith(" a/s")) parts.add(part.substring(0, part.length() - 4) + (many ? " arrive and start" : " arrives and starts"));
            else if (part.endsWith(" t")) parts.add(part.substring(0, part.length() - 2) + (many ? " finish" : " finishes"));
            else parts.add(part);
        }
        return String.join(", ", parts);
    }

    static Result simulate(List<Job> inputJobs, double p, double startMin) {
        List<Job> sorted = new ArrayList<>(inputJobs);
        sorted.sort(Comparator.<Job>comparingDouble(j -> j.arrivalMin).thenComparingInt(j -> j.order));

        int n = sorted.size();
        double[] rem = new double[n];
        boolean[] started = new boolean[n];
        boolean[] done = new boolean[n];
        for (int i = 0; i < n; i++) rem[i] = sorted.get(i).cpuMin;

        Result res = new Result();
        double t = startMin;

        List<String> initialArrived = new ArrayList<>();
        List<JobState> initialStates = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            if (sorted.get(i).arrivalMin <= t + EPS) {
                started[i] = true;
                initialArrived.add(sorted.get(i).id);
                initialStates.add(new JobState(sorted.get(i).id, rem[i], false));
            }
        }
        if (!initialArrived.isEmpty()) {
            res.rows.add(new EventRow(t, String.join(", ", initialArrived) + " a/s",
                    0, 0, 0, 0, initialStates, false));
        }

        int maxSteps = Math.max(1000, n * 4 + 100);
        for (int step = 0; step < maxSteps; step++) {
            List<Integer> active = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                if (started[i] && !done[i]) active.add(i);
            }

            if (active.isEmpty()) {
                double nextArr = Double.POSITIVE_INFINITY;
                for (int i = 0; i < n; i++) {
                    if (!started[i] && sorted.get(i).arrivalMin < nextArr) nextArr = sorted.get(i).arrivalMin;
                }
                if (Double.isInfinite(nextArr)) {
                    res.endTime = t;
                    break;
                }
                if (nextArr - t > EPS) {
                    res.slices.add(new TimelineSlice(t, nextArr, 0, 0));
                }
                t = nextArr;
                List<String> arrivedNow = new ArrayList<>();
                List<JobState> states = new ArrayList<>();
                for (int i = 0; i < n; i++) {
                    if (!started[i] && sorted.get(i).arrivalMin <= t + EPS) {
                        started[i] = true;
                        arrivedNow.add(sorted.get(i).id);
                        states.add(new JobState(sorted.get(i).id, rem[i], false));
                    }
                }
                res.rows.add(new EventRow(t, String.join(", ", arrivedNow) + " a/s",
                        0, 0, 0, 0, states, false));
                continue;
            }

            int nj = active.size();
            double cpuUtil = 1.0 - Math.pow(p, nj);
            double rate = cpuUtil / nj;

            double nextArr = Double.POSITIVE_INFINITY;
            for (int i = 0; i < n; i++) {
                if (!started[i] && sorted.get(i).arrivalMin > t + EPS && sorted.get(i).arrivalMin < nextArr) {
                    nextArr = sorted.get(i).arrivalMin;
                }
            }
            double minFinishDt = Double.POSITIVE_INFINITY;
            for (int i : active) {
                double dt = rem[i] / rate;
                if (dt < minFinishDt) minFinishDt = dt;
            }

            double et = Math.min(nextArr - t, minFinishDt);
            double hw = et * rate;
            double nextT = t + et;

            List<String> finishedNow = new ArrayList<>();
            List<JobState> states = new ArrayList<>();
            for (int i : active) {
                rem[i] -= hw;
                boolean finished = rem[i] <= EPS;
                if (finished) {
                    rem[i] = 0;
                    done[i] = true;
                    res.finishTime.put(sorted.get(i).order, nextT);
                    finishedNow.add(sorted.get(i).id);
                }
                states.add(new JobState(sorted.get(i).id, Math.max(0, rem[i]), finished));
            }

            List<String> arrivedNow = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                if (!started[i] && sorted.get(i).arrivalMin <= nextT + EPS) {
                    started[i] = true;
                    arrivedNow.add(sorted.get(i).id);
                    states.add(new JobState(sorted.get(i).id, rem[i], false));
                }
            }

            boolean everythingDone = true;
            for (int i = 0; i < n; i++) {
                if (!done[i]) { everythingDone = false; break; }
            }

            String eventLabel = buildEventLabel(finishedNow, arrivedNow);
            res.rows.add(new EventRow(nextT, eventLabel, nj, rate, et, hw, states, everythingDone));
            res.slices.add(new TimelineSlice(t, nextT, nj, cpuUtil));
            t = nextT;

            if (everythingDone) {
                res.endTime = t;
                break;
            }
        }
        return res;
    }

    private static String buildEventLabel(List<String> finished, List<String> arrived) {
        List<String> parts = new ArrayList<>();
        if (!finished.isEmpty()) parts.add(String.join(", ", finished) + " t");
        if (!arrived.isEmpty()) parts.add(String.join(", ", arrived) + " a/s");
        return parts.isEmpty() ? "step" : String.join(" · ", parts);
    }

    // ============================ COMPONENTS ============================

    static class FormulaStrip extends Row {
        private static final long serialVersionUID = 1L;
        FormulaStrip(String formula) {
            super(new BorderLayout());
            setBorder(new EmptyBorder(8, 18, 8, 8));
            add(body(formula, 15, Theme.text()), BorderLayout.CENTER);
        }
        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = smooth(g);
            g2.setColor(Theme.cyan());
            g2.fill(new RoundRectangle2D.Double(0, 0, 4, getHeight(), 4, 4));
            g2.dispose();
        }
    }

    static class SummaryCard extends JPanel {
        private static final long serialVersionUID = 1L;
        private final boolean accent;

        SummaryCard(String caption, String value, String note, boolean accent) {
            this.accent = accent;
            setOpaque(false);
            setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
            setBorder(new EmptyBorder(12, 16, 12, 16));
            JLabel c = new SafeLabel(caption);
            c.setFont(Fonts.label(8f));
            c.setForeground(Theme.muted());
            add(c);
            add(Box.createVerticalStrut(6));
            add(body(value, 23, accent ? Theme.green() : Theme.text()));
            add(Box.createVerticalStrut(4));
            add(body(note, 11, Theme.muted()));
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = smooth(g);
            RoundRectangle2D box = new RoundRectangle2D.Double(0.75, 0.75, getWidth() - 1.5, getHeight() - 1.5, 18, 18);
            g2.setColor(Theme.panel());
            g2.fill(box);
            g2.setColor(accent ? Theme.green() : Theme.inputLine());
            g2.setStroke(new BasicStroke(accent ? 2f : 1.5f));
            g2.draw(box);
            g2.dispose();
        }
    }

    /** 8-column multiprogramming trace table: TIME, EVENT, NJ, %CPU/J, ET, HW/J, J#, TIMELEFT. */
    static class MultiTable extends JComponent {
        private static final long serialVersionUID = 1L;
        static final String[] HEAD = {"TIME", "EVENT", "NJ", "%CPU/J", "ET", "HW/J", "J#", "TIMELEFT"};
        static final double[] WEIGHT = {0.10, 0.19, 0.06, 0.14, 0.10, 0.13, 0.10, 0.18};
        static final int HEAD_H = 28, SUB_H = 22, MIN_ROW_H = 28;
        private final transient List<EventRow> rows;
        private final TimeFormat timeFormat;
        private int highlightedRow = -1;
        private java.util.function.IntConsumer hoverCb;

        MultiTable(List<EventRow> rows, TimeFormat timeFormat) {
            this.rows = rows;
            this.timeFormat = timeFormat;
            setAlignmentX(LEFT_ALIGNMENT);
            addMouseMotionListener(new MouseAdapter() {
                @Override public void mouseMoved(MouseEvent e) {
                    int y = 2 + HEAD_H;
                    int found = -1;
                    for (int i = 0; i < rows.size(); i++) {
                        int rh = rowHeight(rows.get(i));
                        if (e.getY() >= y && e.getY() < y + rh) { found = i; break; }
                        y += rh;
                    }
                    if (found != highlightedRow) {
                        highlightedRow = found;
                        if (hoverCb != null) hoverCb.accept(found > 0 ? found - 1 : -1);
                        repaint();
                    }
                }
            });
            addMouseListener(new MouseAdapter() {
                @Override public void mouseExited(MouseEvent e) {
                    if (highlightedRow != -1) {
                        highlightedRow = -1;
                        if (hoverCb != null) hoverCb.accept(-1);
                        repaint();
                    }
                }
            });
        }

        void onHoverRow(java.util.function.IntConsumer cb) { this.hoverCb = cb; }
        void setHighlightedRow(int sliceIdx) {
            int target = sliceIdx >= 0 ? sliceIdx + 1 : -1;
            if (target != highlightedRow) { highlightedRow = target; repaint(); }
        }

        private int rowHeight(EventRow r) {
            return Math.max(MIN_ROW_H, r.states.size() * SUB_H + 6);
        }

        @Override public Dimension getPreferredSize() {
            int totalH = HEAD_H + 3;
            for (EventRow r : rows) totalH += rowHeight(r);
            return new Dimension(360, totalH);
        }

        @Override public Dimension getMaximumSize() {
            return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = smooth(g);
            int w = getWidth(), h = getPreferredSize().height;
            double[] x = new double[HEAD.length + 1];
            x[0] = 1.5;
            for (int c = 0; c < HEAD.length; c++) x[c + 1] = x[c] + (w - 3) * WEIGHT[c];

            RoundRectangle2D box = new RoundRectangle2D.Double(0.75, 0.75, w - 1.5, h - 1.5, 20, 20);
            Shape oldClip = g2.getClip();
            g2.clip(box);

            g2.setColor(Theme.panel2());
            g2.fillRect(0, 0, w, HEAD_H + 2);

            int[] rowY = new int[rows.size()];
            int[] rowH = new int[rows.size()];
            int curY = 2 + HEAD_H;
            for (int i = 0; i < rows.size(); i++) {
                EventRow r = rows.get(i);
                rowY[i] = curY;
                rowH[i] = rowHeight(r);
                if (i == highlightedRow) {
                    Color yellow = Theme.yellow();
                    g2.setColor(new Color(yellow.getRed(), yellow.getGreen(), yellow.getBlue(), Theme.dark ? 55 : 95));
                } else if (r.allDone) {
                    Color green = Theme.green();
                    g2.setColor(new Color(green.getRed(), green.getGreen(), green.getBlue(), Theme.dark ? 60 : 75));
                } else {
                    g2.setColor(i % 2 == 0 ? Theme.panel() : Theme.panel2());
                }
                g2.fillRect(0, rowY[i], w, rowH[i]);
                curY += rowH[i];
            }

            g2.setColor(Theme.line());
            g2.setStroke(new BasicStroke(1f));
            for (int i = 0; i < rows.size(); i++) {
                g2.drawLine(0, rowY[i], w, rowY[i]);
            }
            for (int c = 1; c < HEAD.length; c++) {
                g2.drawLine((int) Math.round(x[c]), 0, (int) Math.round(x[c]), h);
            }

            g2.setClip(oldClip);
            g2.setStroke(new BasicStroke(1.5f));
            g2.draw(box);

            g2.setFont(Fonts.label(9f));
            g2.setColor(Theme.muted());
            for (int c = 0; c < HEAD.length; c++) {
                centerText(g2, HEAD[c], (x[c] + x[c + 1]) / 2, middle(g2, 2 + HEAD_H / 2.0));
            }

            g2.setFont(Fonts.body(13f));
            for (int i = 0; i < rows.size(); i++) {
                EventRow r = rows.get(i);
                double midY = rowY[i] + rowH[i] / 2.0;
                double base = middle(g2, midY);

                String[] cols = {
                        formatTime(r.time, timeFormat),
                        r.event,
                        String.valueOf(r.nj),
                        fmtRate(r.rate),
                        fmtRate(r.et),
                        fmtRate(r.hw)
                };

                for (int c = 0; c < cols.length; c++) {
                    g2.setColor(r.allDone && c <= 1 && Theme.dark ? Theme.green() : Theme.text());
                    centerText(g2, cols[c], (x[c] + x[c + 1]) / 2, base);
                }

                double topY = rowY[i] + (rowH[i] - r.states.size() * SUB_H) / 2.0;
                for (int sIdx = 0; sIdx < r.states.size(); sIdx++) {
                    JobState st = r.states.get(sIdx);
                    double subMid = topY + sIdx * SUB_H + SUB_H / 2.0;
                    double subBase = middle(g2, subMid);
                    g2.setColor(st.finishedNow ? Theme.green() : Theme.text());
                    centerText(g2, st.id, (x[6] + x[7]) / 2, subBase);
                    centerText(g2, String.format("%.2f", st.timeLeft), (x[7] + x[8]) / 2, subBase);
                }
            }
            g2.dispose();
        }
    }

    /** Proportional timeline showing active degree of multiprogramming NJ & CPU utilization. */
    static class MultiTimeline extends JComponent {
        private static final long serialVersionUID = 1L;
        static final int BAR = 34;
        private final transient List<TimelineSlice> slices;
        private final TimeFormat timeFormat;
        private int highlightedSlice = -1;
        private double animProgress = 1.0;
        private javax.swing.Timer animTimer;
        private java.util.function.IntConsumer hoverCb;

        MultiTimeline(List<TimelineSlice> slices, TimeFormat timeFormat) {
            this.slices = slices;
            this.timeFormat = timeFormat;
            setAlignmentX(LEFT_ALIGNMENT);
            ToolTipManager.sharedInstance().registerComponent(this);
            addMouseMotionListener(new MouseAdapter() {
                @Override public void mouseMoved(MouseEvent e) {
                    int found = sliceAt(e.getX());
                    if (found != highlightedSlice) {
                        highlightedSlice = found;
                        if (hoverCb != null) hoverCb.accept(found);
                        repaint();
                    }
                }
            });
            addMouseListener(new MouseAdapter() {
                @Override public void mouseExited(MouseEvent e) {
                    if (highlightedSlice != -1) {
                        highlightedSlice = -1;
                        if (hoverCb != null) hoverCb.accept(-1);
                        repaint();
                    }
                }
            });
        }

        void play() {
            if (slices.isEmpty()) return;
            if (animTimer != null && animTimer.isRunning()) animTimer.stop();
            animProgress = 0.0;
            repaint();
            animTimer = new javax.swing.Timer(25, e -> {
                animProgress += 0.04;
                if (animProgress >= 1.0) {
                    animProgress = 1.0;
                    ((javax.swing.Timer) e.getSource()).stop();
                }
                repaint();
            });
            animTimer.start();
        }

        void onHoverSlice(java.util.function.IntConsumer cb) { this.hoverCb = cb; }
        void setHighlightedSlice(int sliceIdx) {
            if (sliceIdx != highlightedSlice) { highlightedSlice = sliceIdx; repaint(); }
        }

        private int sliceAt(int mx) {
            if (slices.isEmpty()) return -1;
            double start = slices.get(0).from, end = slices.get(slices.size() - 1).to;
            double scale = (getWidth() - 3) / Math.max(1e-6, end - start);
            for (int i = 0; i < slices.size(); i++) {
                TimelineSlice s = slices.get(i);
                double x1 = 1.5 + (s.from - start) * scale, x2 = 1.5 + (s.to - start) * scale;
                if (mx >= x1 && mx <= x2) return i;
            }
            return -1;
        }

        @Override public String getToolTipText(MouseEvent e) {
            int idx = sliceAt(e.getX());
            if (idx < 0) return null;
            TimelineSlice s = slices.get(idx);
            return String.format("%s → %s | NJ=%d | CPU Util=%.3f%%",
                    formatTime(s.from, timeFormat), formatTime(s.to, timeFormat), s.nj, s.cpuUtil * 100);
        }

        @Override public Dimension getPreferredSize() { return new Dimension(300, BAR + 3 + 2 + 16); }
        @Override public Dimension getMaximumSize()   { return new Dimension(Integer.MAX_VALUE, getPreferredSize().height); }

        @Override protected void paintComponent(Graphics g) {
            if (slices.isEmpty()) return;
            Graphics2D g2 = smooth(g);
            int w = getWidth();
            double start = slices.get(0).from;
            double end = slices.get(slices.size() - 1).to;
            double scale = (w - 3) / Math.max(1e-6, end - start);
            RoundRectangle2D bar = new RoundRectangle2D.Double(0.75, 0.75, w - 1.5, BAR + 1.5, 16, 16);

            Shape oldClip = g2.getClip();
            g2.clip(bar);
            double maxDrawX = 1.5 + (w - 3) * animProgress;
            g2.setFont(Fonts.body(12f));
            for (int i = 0; i < slices.size(); i++) {
                TimelineSlice s = slices.get(i);
                double x1 = 1.5 + (s.from - start) * scale, x2 = Math.min(maxDrawX, 1.5 + (s.to - start) * scale);
                if (x2 <= x1) continue;
                g2.setColor(s.nj == 0 ? Theme.panel2() : blockColor(s.nj - 1, i == highlightedSlice ? 1.0 : 0.85));
                g2.fill(new Rectangle.Double(x1, 0, x2 - x1, BAR + 3));
                if (i == highlightedSlice) {
                    g2.setColor(Theme.yellow());
                    g2.setStroke(new BasicStroke(2f));
                    g2.draw(new Rectangle.Double(x1, 1, x2 - x1, BAR + 1));
                }
                g2.setColor(Theme.panel());
                g2.setStroke(new BasicStroke(1f));
                g2.draw(new Line2D.Double(x2, 0, x2, BAR + 3));

                String fullLbl = s.nj == 0 ? "idle" : String.format("NJ=%d (%.0f%%)", s.nj, s.cpuUtil * 100);
                String shortLbl = s.nj == 0 ? "idle" : "NJ=" + s.nj;
                String lbl = g2.getFontMetrics().stringWidth(fullLbl) < x2 - x1 - 6 ? fullLbl
                        : (g2.getFontMetrics().stringWidth(shortLbl) < x2 - x1 - 4 ? shortLbl : null);
                if (lbl != null) {
                    g2.setColor(s.nj == 0 ? Theme.muted() : glyph());
                    centerText(g2, lbl, (x1 + x2) / 2, middle(g2, 1.5 + BAR / 2.0));
                }
            }
            g2.setClip(oldClip);
            g2.setColor(Theme.line());
            g2.setStroke(new BasicStroke(1.5f));
            g2.draw(bar);

            g2.setFont(Fonts.body(10f));
            g2.setColor(Theme.muted());
            FontMetrics fm = g2.getFontMetrics();
            List<Double> marks = new ArrayList<>();
            for (TimelineSlice s : slices) marks.add(s.from);
            marks.add(end);
            double lastRight = -100;
            for (double t : marks) {
                String lbl = formatTime(t, timeFormat);
                int tw = fm.stringWidth(lbl);
                double x = 1.5 + (t - start) * scale;
                double lx = Math.max(0, Math.min(w - tw, x - tw / 2.0));
                if (lx < lastRight + 6) continue;
                g2.drawString(lbl, (float) lx, BAR + 3 + 2 + fm.getAscent());
                lastRight = lx + tw;
            }
            g2.dispose();
        }
    }

    static class JobSummaryTable extends JComponent {
        private static final long serialVersionUID = 1L;
        static final String[] HEAD = {"JOB", "AT", "BT", "FINISH TIME", "ELAPSED"};
        static final double[] WEIGHT = {0.16, 0.21, 0.21, 0.21, 0.21};
        static final int HEAD_H = 27, ROW = 29;
        private final String[][] rows;

        JobSummaryTable(String[][] rows) {
            this.rows = rows;
            setAlignmentX(LEFT_ALIGNMENT);
        }

        @Override public Dimension getPreferredSize() { return new Dimension(300, HEAD_H + ROW * rows.length + 3); }
        @Override public Dimension getMaximumSize()   { return new Dimension(Integer.MAX_VALUE, getPreferredSize().height); }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = smooth(g);
            int w = getWidth(), h = getPreferredSize().height;
            double[] x = new double[HEAD.length + 1];
            x[0] = 1.5;
            for (int c = 0; c < HEAD.length; c++) x[c + 1] = x[c] + (w - 3) * WEIGHT[c];

            RoundRectangle2D box = new RoundRectangle2D.Double(0.75, 0.75, w - 1.5, h - 1.5, 20, 20);
            Shape oldClip = g2.getClip();
            g2.clip(box);
            g2.setColor(Theme.panel2());
            g2.fillRect(0, 0, w, HEAD_H + 2);
            for (int i = 0; i < rows.length; i++) {
                g2.setColor(i % 2 == 0 ? Theme.panel() : Theme.panel2());
                g2.fillRect(0, 2 + HEAD_H + i * ROW, w, ROW + 2);
            }
            g2.setColor(Theme.line());
            g2.setStroke(new BasicStroke(1f));
            for (int c = 1; c < HEAD.length; c++) {
                g2.drawLine((int) Math.round(x[c]), 0, (int) Math.round(x[c]), h);
            }
            g2.setClip(oldClip);
            g2.setStroke(new BasicStroke(1.5f));
            g2.draw(box);

            g2.setFont(Fonts.label(9f));
            g2.setColor(Theme.muted());
            for (int c = 0; c < HEAD.length; c++) {
                centerText(g2, HEAD[c], (x[c] + x[c + 1]) / 2, middle(g2, 2 + HEAD_H / 2.0));
            }
            g2.setFont(Fonts.body(13f));
            g2.setColor(Theme.text());
            for (int i = 0; i < rows.length; i++) {
                double midY = middle(g2, 2 + HEAD_H + i * ROW + ROW / 2.0);
                for (int c = 0; c < HEAD.length; c++) {
                    centerText(g2, rows[i][c], (x[c] + x[c + 1]) / 2, midY);
                }
            }
            g2.dispose();
        }
    }
}
