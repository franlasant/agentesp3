package com.mycompany.agentesp3.gui;

import com.mycompany.agentesp3.agents.MissionContext;
import com.mycompany.agentesp3.model.RescueObjective;
import com.mycompany.agentesp3.model.RunControl;
import com.mycompany.agentesp3.model.RunStatus;
import com.mycompany.agentesp3.model.grid.GridAction;
import com.mycompany.agentesp3.model.grid.GridBumpers;
import com.mycompany.agentesp3.model.grid.GridEnergy;
import com.mycompany.agentesp3.model.grid.GridPosition;
import com.mycompany.agentesp3.navigation.CellType;
import com.mycompany.agentesp3.navigation.MentalMap;
import com.mycompany.agentesp3.navigation.PathPlanner;
import com.mycompany.agentesp3.protocol.AclLogger;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.GridLayout;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;

/**
 * Interfaz gráfica Swing en tiempo real para la Práctica 3 (Rescate Multiagente en Grid 2D).
 *
 * Inspirada en la paleta y diseño de agentesp2/GridVisualizerGui, actualizada siempre de forma
 * segura en el Event Dispatch Thread mediante SwingUtilities.invokeLater.
 *
 * Visualiza simultáneamente:
 * 1. Mapa mental en vivo (niebla de guerra, muros, fronteras, trayectoria, plan A*, renos y cabaña).
 * 2. Ciclo de vida y estado actual de los 4 agentes JADE (Santa, Buscador, Rudolph, Elfo).
 * 3. Flujo de mensajes FIPA ACL intercambiados (emisor, receptor, performativa, conversación, contenido).
 * 4. Estado oficial del run y eventos HTTP con DBA Lab.
 */
public class RescueMonitorGui extends JFrame implements MissionContext.Observer, AclLogger.Listener {

    private static final Color BG_DARK = new Color(18, 22, 31);
    private static final Color PANEL_BG = new Color(28, 34, 48);
    private static final Color CARD_BG = new Color(34, 42, 60);
    private static final Color PANEL_BORDER = new Color(55, 65, 90);
    private static final Color TEXT_PRIMARY = new Color(235, 240, 250);
    private static final Color TEXT_MUTED = new Color(155, 168, 195);

    private static final Color COLOR_UNKNOWN = new Color(32, 38, 52);
    private static final Color COLOR_FREE_FRONTIER = new Color(46, 115, 160);
    private static final Color COLOR_VISITED = new Color(34, 72, 112);
    private static final Color COLOR_OBSTACLE = new Color(210, 65, 75);
    private static final Color COLOR_AGENT = new Color(0, 220, 145);
    private static final Color COLOR_TARGET_REINDEER = new Color(255, 195, 0);
    private static final Color COLOR_TARGET_CABIN = new Color(120, 235, 100);
    private static final Color COLOR_RESCUED = new Color(255, 145, 75);
    private static final Color COLOR_TRAIL = new Color(0, 230, 180, 160);
    private static final Color COLOR_PLAN = new Color(235, 140, 255, 210);
    private static final Color COLOR_COARSE_BLOCKED = new Color(255, 85, 220);
    private static final Color COLOR_COARSE_GRID = new Color(70, 130, 180, 75);

    private static final DateTimeFormatter LOG_TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final long MIN_RENDER_INTERVAL_MS = 120L;
    private static final int MAX_TRAJECTORY_POINTS = 8000;
    private static final int MAX_FULL_SNAPSHOT_CELLS = 35000;
    private static final int MAX_LOG_CHARS = 25000;

    private static final String[] SPEED_LABELS = {
        "Turbo (0 ms)", "Rápida (3 ms)", "Normal (12 ms)", "Cómoda (35 ms)", "Lenta (90 ms)"
    };
    private static final long[] SPEED_DELAYS_MS = {0L, 3L, 12L, 35L, 90L};

    private final MissionContext missionContext;
    private final int knownWorldWidth;
    private final int knownWorldHeight;

    private volatile boolean fullMapView = true;
    private volatile boolean showCoarseBlocks = true;

    private volatile long lastRenderTimestampMs = 0L;
    private final AtomicBoolean renderPending = new AtomicBoolean(false);

    // Estado visual
    private final RescueGridCanvas canvas = new RescueGridCanvas();
    private final JLabel lblChallenge = new JLabel("Misión de Rescate");
    private final JLabel lblRunBadge = new JLabel("RUN: pendiente");
    private final JLabel lblReindeer = new JLabel("Renos: 0 / 8");
    private final JLabel lblObjective = new JLabel("Objetivo: -");
    private final JLabel lblSteps = new JLabel("Pasos: 0");
    private final JLabel lblPlanner = new JLabel("A*: 0 | Heurística: -");
    private final JProgressBar energyBar = new JProgressBar(0, 100);

    private final Map<String, JLabel> agentStateLabels = new HashMap<>();
    private final Map<String, JLabel> agentDetailLabels = new HashMap<>();

    private final DefaultTableModel aclTableModel;
    private final JTable aclTable;
    private int aclCounter = 0;

    private final JTextArea dbaLogArea = new JTextArea(8, 30);

    // Snapshot del mapa para renderizado en EDT
    private Map<GridPosition, CellType> snapshotCells = Map.of();
    private Map<GridPosition, Integer> snapshotVisits = Map.of();
    private int mapMinX = 0, mapMaxX = 14, mapMinY = 0, mapMaxY = 14;
    private GridPosition agentPosition;
    private RescueObjective currentObjective;
    private final List<GridPosition> trajectory = new ArrayList<>();
    private List<GridPosition> rescuedPositions = List.of();
    private List<GridAction> plannedActions = List.of();
    private int snapshotCoarseStep = 0;
    private List<int[]> snapshotBlockedCoarseEdges = List.of();
    private int initialEnergy = -1;

    private JButton btnPause;
    private JButton btnViewMode;

    public static RescueMonitorGui createAndAttach(MissionContext context, String title) {
        if (GraphicsEnvironment.isHeadless()
                || "false".equalsIgnoreCase(System.getenv("RESCUE_GUI"))) {
            return null;
        }
        final RescueMonitorGui[] holder = new RescueMonitorGui[1];
        try {
            SwingUtilities.invokeAndWait(() -> {
                RescueMonitorGui gui = new RescueMonitorGui(context, title);
                context.setObserver(gui);
                context.getBackend().setEventListener(gui::appendDbaEvent);
                AclLogger.addListener(gui);
                gui.setVisible(true);
                holder[0] = gui;
            });
        } catch (Exception e) {
            System.err.println("[RescueMonitorGui] No se pudo inicializar la GUI Swing: " + e.getMessage());
        }
        return holder[0];
    }

    public RescueMonitorGui(String challengeTitle) {
        this(null, challengeTitle);
    }

    public RescueMonitorGui(MissionContext context, String challengeTitle) {
        super("DBA Lab - Práctica 3: Rescate Multiagente (JADE + FIPA ACL)");
        this.missionContext = context;
        this.knownWorldWidth = context != null ? context.getBackend().getKnownWorldWidth() : -1;
        this.knownWorldHeight = context != null ? context.getBackend().getKnownWorldHeight() : -1;
        this.fullMapView = (knownWorldWidth <= 1200 && knownWorldHeight <= 1200);
        setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        setMinimumSize(new Dimension(1260, 780));
        setPreferredSize(new Dimension(1380, 860));
        getContentPane().setBackground(BG_DARK);
        setLayout(new BorderLayout(8, 8));

        lblChallenge.setText(challengeTitle != null ? challengeTitle : "Rescate en Grid 2D");

        // Tabla de mensajes ACL
        String[] cols = {"#", "Hora", "Emisor → Receptor", "Performativa", "Conversación", "Contenido"};
        aclTableModel = new DefaultTableModel(cols, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
        aclTable = new JTable(aclTableModel);
        configureAclTable();

        add(buildTopHeaderBar(), BorderLayout.NORTH);
        add(buildCenterSplitPane(), BorderLayout.CENTER);
        add(buildBottomLegendBar(), BorderLayout.SOUTH);

        pack();
        setLocationRelativeTo(null);
    }

    private JPanel buildTopHeaderBar() {
        JPanel header = new JPanel(new BorderLayout(10, 6));
        header.setBackground(PANEL_BG);
        header.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, PANEL_BORDER),
                new EmptyBorder(8, 12, 8, 12)));

        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 0));
        left.setOpaque(false);
        lblChallenge.setForeground(TEXT_PRIMARY);
        lblChallenge.setFont(new Font("SansSerif", Font.BOLD, 15));
        left.add(lblChallenge);

        lblRunBadge.setOpaque(true);
        lblRunBadge.setBackground(new Color(45, 70, 115));
        lblRunBadge.setForeground(Color.WHITE);
        lblRunBadge.setFont(new Font("Monospaced", Font.BOLD, 12));
        lblRunBadge.setBorder(new EmptyBorder(4, 10, 4, 10));
        left.add(lblRunBadge);

        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 14, 0));
        right.setOpaque(false);
        styleMetricLabel(lblReindeer, COLOR_TARGET_REINDEER);
        styleMetricLabel(lblObjective, TEXT_PRIMARY);
        styleMetricLabel(lblSteps, new Color(110, 220, 255));
        styleMetricLabel(lblPlanner, TEXT_MUTED);

        energyBar.setPreferredSize(new Dimension(135, 20));
        energyBar.setStringPainted(true);
        energyBar.setString("Energía: -");
        energyBar.setBackground(BG_DARK);
        energyBar.setForeground(new Color(40, 190, 120));

        right.add(lblReindeer);
        right.add(lblObjective);
        right.add(lblSteps);
        right.add(energyBar);
        right.add(lblPlanner);

        header.add(left, BorderLayout.WEST);
        header.add(right, BorderLayout.EAST);
        return header;
    }

    private void styleMetricLabel(JLabel lbl, Color fg) {
        lbl.setForeground(fg);
        lbl.setFont(new Font("Monospaced", Font.BOLD, 12));
    }

    private JSplitPane buildCenterSplitPane() {
        JPanel leftMapContainer = new JPanel(new BorderLayout(0, 6));
        leftMapContainer.setBackground(BG_DARK);
        leftMapContainer.setBorder(new EmptyBorder(4, 8, 4, 4));
        leftMapContainer.add(buildMapControlToolbar(), BorderLayout.NORTH);
        canvas.setBorder(new LineBorder(PANEL_BORDER, 1));
        leftMapContainer.add(canvas, BorderLayout.CENTER);

        JPanel rightContainer = new JPanel(new BorderLayout(8, 8));
        rightContainer.setBackground(BG_DARK);
        rightContainer.setBorder(new EmptyBorder(4, 4, 4, 8));

        // 1. Tarjetas de ciclo de vida de los 4 agentes
        JPanel agentsPanel = new JPanel(new GridLayout(2, 2, 8, 8));
        agentsPanel.setOpaque(false);
        agentsPanel.add(createAgentCard("SANTA", "Santa Claus (DBA: SANTA)"));
        agentsPanel.add(createAgentCard("BUSCADOR", "Buscador (DBA: PRINCIPAL)"));
        agentsPanel.add(createAgentCard("RUDOLPH", "Rudolph (DBA: RUDOLPH)"));
        agentsPanel.add(createAgentCard("ELFO", "Elfo Traductor (Solo JADE)"));
        rightContainer.add(agentsPanel, BorderLayout.NORTH);

        // 2. División vertical entre Tabla ACL y Log DBA Lab
        JPanel aclPanel = new JPanel(new BorderLayout(4, 4));
        aclPanel.setBackground(PANEL_BG);
        aclPanel.setBorder(BorderFactory.createCompoundBorder(
                new LineBorder(PANEL_BORDER, 1), new EmptyBorder(6, 6, 6, 6)));
        JLabel aclTitle = new JLabel("Flujo de Mensajes FIPA ACL en Tiempo Real");
        aclTitle.setForeground(TEXT_PRIMARY);
        aclTitle.setFont(new Font("SansSerif", Font.BOLD, 13));
        aclPanel.add(aclTitle, BorderLayout.NORTH);
        JScrollPane aclScroll = new JScrollPane(aclTable);
        aclScroll.getViewport().setBackground(BG_DARK);
        aclPanel.add(aclScroll, BorderLayout.CENTER);

        JPanel dbaPanel = new JPanel(new BorderLayout(4, 4));
        dbaPanel.setBackground(PANEL_BG);
        dbaPanel.setBorder(BorderFactory.createCompoundBorder(
                new LineBorder(PANEL_BORDER, 1), new EmptyBorder(6, 6, 6, 6)));
        JLabel dbaTitle = new JLabel("Eventos HTTP / Estado Oficial DBA Lab");
        dbaTitle.setForeground(TEXT_PRIMARY);
        dbaTitle.setFont(new Font("SansSerif", Font.BOLD, 13));
        dbaPanel.add(dbaTitle, BorderLayout.NORTH);

        dbaLogArea.setEditable(false);
        dbaLogArea.setBackground(BG_DARK);
        dbaLogArea.setForeground(new Color(185, 220, 200));
        dbaLogArea.setFont(new Font("Monospaced", Font.PLAIN, 11));
        dbaLogArea.setLineWrap(true);
        dbaLogArea.setWrapStyleWord(true);
        dbaPanel.add(new JScrollPane(dbaLogArea), BorderLayout.CENTER);

        JSplitPane rightSplit = new JSplitPane(JSplitPane.VERTICAL_SPLIT, aclPanel, dbaPanel);
        rightSplit.setResizeWeight(0.68);
        rightSplit.setBackground(BG_DARK);
        rightSplit.setBorder(null);
        rightContainer.add(rightSplit, BorderLayout.CENTER);

        JSplitPane mainSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, leftMapContainer, rightContainer);
        mainSplit.setResizeWeight(0.46);
        mainSplit.setBackground(BG_DARK);
        mainSplit.setBorder(null);
        return mainSplit;
    }

    private JPanel createAgentCard(String roleKey, String title) {
        JPanel card = new JPanel(new BorderLayout(4, 4));
        card.setBackground(CARD_BG);
        card.setBorder(BorderFactory.createCompoundBorder(
                new LineBorder(PANEL_BORDER, 1), new EmptyBorder(6, 8, 6, 8)));

        JPanel topRow = new JPanel(new BorderLayout(6, 0));
        topRow.setOpaque(false);
        JLabel lblTitle = new JLabel(title);
        lblTitle.setForeground(TEXT_PRIMARY);
        lblTitle.setFont(new Font("SansSerif", Font.BOLD, 12));

        JLabel lblState = new JLabel("INICIANDO");
        lblState.setOpaque(true);
        lblState.setBackground(new Color(60, 72, 98));
        lblState.setForeground(Color.WHITE);
        lblState.setFont(new Font("Monospaced", Font.BOLD, 11));
        lblState.setHorizontalAlignment(SwingConstants.CENTER);
        lblState.setBorder(new EmptyBorder(2, 6, 2, 6));

        topRow.add(lblTitle, BorderLayout.WEST);
        topRow.add(lblState, BorderLayout.EAST);

        JLabel lblDetail = new JLabel("Esperando arranque en contenedor JADE...");
        lblDetail.setForeground(TEXT_MUTED);
        lblDetail.setFont(new Font("SansSerif", Font.PLAIN, 11));

        card.add(topRow, BorderLayout.NORTH);
        card.add(lblDetail, BorderLayout.CENTER);

        agentStateLabels.put(roleKey, lblState);
        agentDetailLabels.put(roleKey, lblDetail);
        return card;
    }

    private void configureAclTable() {
        aclTable.setBackground(BG_DARK);
        aclTable.setForeground(TEXT_PRIMARY);
        aclTable.setGridColor(new Color(45, 52, 70));
        aclTable.setRowHeight(22);
        aclTable.setFont(new Font("Monospaced", Font.PLAIN, 11));
        aclTable.getTableHeader().setBackground(PANEL_BG);
        aclTable.getTableHeader().setForeground(TEXT_PRIMARY);
        aclTable.getTableHeader().setFont(new Font("SansSerif", Font.BOLD, 11));

        aclTable.getColumnModel().getColumn(0).setPreferredWidth(32);
        aclTable.getColumnModel().getColumn(1).setPreferredWidth(76);
        aclTable.getColumnModel().getColumn(2).setPreferredWidth(145);
        aclTable.getColumnModel().getColumn(3).setPreferredWidth(118);
        aclTable.getColumnModel().getColumn(4).setPreferredWidth(125);
        aclTable.getColumnModel().getColumn(5).setPreferredWidth(260);

        aclTable.getColumnModel().getColumn(3).setCellRenderer(new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable table, Object value,
                                                           boolean isSelected, boolean hasFocus, int row, int col) {
                Component c = super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, col);
                String perf = value != null ? value.toString() : "";
                c.setBackground(isSelected ? new Color(55, 85, 130) : BG_DARK);
                if (perf.contains("ACCEPT") || perf.startsWith("INFORM")) {
                    c.setForeground(new Color(90, 235, 155));
                } else if (perf.equals("CFP") || perf.equals("PROPOSE")) {
                    c.setForeground(new Color(255, 205, 80));
                } else if (perf.equals("REQUEST") || perf.equals("AGREE") || perf.startsWith("QUERY")) {
                    c.setForeground(new Color(105, 205, 255));
                } else if (perf.contains("REJECT") || perf.equals("FAILURE")
                        || perf.contains("UNDERSTOOD") || perf.equals("CANCEL")) {
                    c.setForeground(new Color(255, 105, 115));
                } else {
                    c.setForeground(TEXT_MUTED);
                }
                setFont(new Font("Monospaced", Font.BOLD, 11));
                return c;
            }
        });
    }

    private JPanel buildMapControlToolbar() {
        JPanel bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        bar.setBackground(PANEL_BG);
        bar.setBorder(new LineBorder(PANEL_BORDER, 1));

        btnPause = new JButton("Pausar");
        styleControlButton(btnPause, new Color(45, 70, 115));
        btnPause.addActionListener(e -> {
            if (missionContext == null) return;
            boolean nextPaused = !missionContext.isPaused();
            missionContext.setPaused(nextPaused);
            updatePauseButtonStyle(nextPaused);
        });

        JButton btnStep = new JButton("+1 Paso");
        styleControlButton(btnStep, CARD_BG);
        btnStep.setToolTipText("Pausa y avanza exactamente 1 paso");
        btnStep.addActionListener(e -> {
            if (missionContext == null) return;
            updatePauseButtonStyle(true);
            missionContext.requestSingleStep();
        });

        JLabel lblSpeed = new JLabel("Velocidad:");
        lblSpeed.setForeground(TEXT_MUTED);
        lblSpeed.setFont(new Font("SansSerif", Font.BOLD, 11));

        JComboBox<String> cmbSpeed = new JComboBox<>(SPEED_LABELS);
        cmbSpeed.setFont(new Font("SansSerif", Font.PLAIN, 11));
        cmbSpeed.setSelectedIndex(selectClosestSpeedIndex());
        cmbSpeed.addActionListener(e -> {
            int idx = cmbSpeed.getSelectedIndex();
            if (missionContext != null && idx >= 0 && idx < SPEED_DELAYS_MS.length) {
                missionContext.setUiStepDelayMs(SPEED_DELAYS_MS[idx]);
            }
        });

        btnViewMode = new JButton(fullMapView ? "Vista: Mapa completo" : "Vista: Cámara 91×91");
        styleControlButton(btnViewMode, new Color(36, 92, 98));
        btnViewMode.setToolTipText("Alterna entre ver el laberinto entero o hacer zoom 91×91 sobre el agente");
        btnViewMode.addActionListener(e -> {
            fullMapView = !fullMapView;
            btnViewMode.setText(fullMapView ? "Vista: Mapa completo" : "Vista: Cámara 91×91");
            canvas.repaint();
        });

        JCheckBox chkCoarse = new JCheckBox("Bloques BFS-Coarse", showCoarseBlocks);
        chkCoarse.setOpaque(false);
        chkCoarse.setForeground(TEXT_PRIMARY);
        chkCoarse.setFont(new Font("SansSerif", Font.PLAIN, 11));
        chkCoarse.addActionListener(e -> {
            showCoarseBlocks = chkCoarse.isSelected();
            canvas.repaint();
        });

        bar.add(btnPause);
        bar.add(btnStep);
        bar.add(lblSpeed);
        bar.add(cmbSpeed);
        bar.add(btnViewMode);
        bar.add(chkCoarse);
        return bar;
    }

    private void styleControlButton(JButton btn, Color bg) {
        btn.setBackground(bg);
        btn.setForeground(Color.WHITE);
        btn.setFocusPainted(false);
        btn.setFont(new Font("SansSerif", Font.BOLD, 11));
        btn.setBorder(BorderFactory.createCompoundBorder(
                new LineBorder(PANEL_BORDER, 1), new EmptyBorder(4, 10, 4, 10)));
    }

    private void updatePauseButtonStyle(boolean paused) {
        if (btnPause == null) return;
        btnPause.setText(paused ? "Reanudar" : "Pausar");
        btnPause.setBackground(paused ? new Color(185, 115, 25) : new Color(45, 70, 115));
    }

    private int selectClosestSpeedIndex() {
        long initDelay = (missionContext != null) ? missionContext.getBackend().getStepDelayMs() : 12L;
        if (initDelay < 0) return 2;
        int bestIdx = 2;
        long bestDiff = Long.MAX_VALUE;
        for (int i = 0; i < SPEED_DELAYS_MS.length; i++) {
            long diff = Math.abs(SPEED_DELAYS_MS[i] - initDelay);
            if (diff < bestDiff) {
                bestDiff = diff;
                bestIdx = i;
            }
        }
        return bestIdx;
    }

    private JPanel buildBottomLegendBar() {
        JPanel legend = new JPanel(new FlowLayout(FlowLayout.CENTER, 16, 5));
        legend.setBackground(PANEL_BG);
        legend.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, PANEL_BORDER));
        legend.add(legendChip("Buscador", COLOR_AGENT));
        legend.add(legendChip("Reno objetivo", COLOR_TARGET_REINDEER));
        legend.add(legendChip("Cabaña Santa", COLOR_TARGET_CABIN));
        legend.add(legendChip("Reno rescatado", COLOR_RESCUED));
        legend.add(legendChip("Muro", COLOR_OBSTACLE));
        legend.add(legendChip("Frontera libre", COLOR_FREE_FRONTIER));
        legend.add(legendChip("Visitada", COLOR_VISITED));
        legend.add(legendChip("Frontera sellada BFS-Coarse", COLOR_COARSE_BLOCKED));
        legend.add(legendChip("Plan A*", COLOR_PLAN));
        return legend;
    }

    private JPanel legendChip(String label, Color color) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 0));
        p.setOpaque(false);
        JPanel box = new JPanel();
        box.setPreferredSize(new Dimension(12, 12));
        box.setBackground(color);
        box.setBorder(new LineBorder(Color.DARK_GRAY, 1));
        JLabel txt = new JLabel(label);
        txt.setForeground(TEXT_MUTED);
        txt.setFont(new Font("SansSerif", Font.PLAIN, 11));
        p.add(box);
        p.add(txt);
        return p;
    }

    // =========================================================================
    // CALLBACKS THREAD-SAFE DESDE JADE / DBA CLIENT
    // =========================================================================

    @Override
    public void onAgentState(String agentRole, String state, String detail) {
        SwingUtilities.invokeLater(() -> {
            JLabel st = agentStateLabels.get(agentRole);
            JLabel dt = agentDetailLabels.get(agentRole);
            if (st != null) {
                st.setText(state);
                st.setBackground(stateColor(state));
            }
            if (dt != null) {
                dt.setText(detail != null ? detail : "");
                dt.setToolTipText(detail);
            }
        });
    }

    @Override
    public void onRunUpdated(long runId, RunControl control) {
        if (control == null) return;
        SwingUtilities.invokeLater(() -> {
            lblRunBadge.setText("RUN #" + runId + " · " + control.getRunStatus()
                    + ("NONE".equals(control.getReasonCode()) ? "" : " (" + control.getReasonCode() + ")"));
            if (control.getRunStatus() == RunStatus.SUCCEEDED) {
                lblRunBadge.setBackground(new Color(25, 135, 84));
            } else if (control.getRunStatus() == RunStatus.ACTIVE) {
                lblRunBadge.setBackground(new Color(35, 95, 175));
            } else {
                lblRunBadge.setBackground(new Color(185, 45, 55));
            }
        });
    }

    @Override
    public void onObjectiveUpdated(RescueObjective objective, int rescuedCount) {
        SwingUtilities.invokeLater(() -> {
            lblReindeer.setText("Renos: " + rescuedCount + " / 8");
            if (objective != null && !objective.isNone()) {
                lblObjective.setText("Objetivo: " + objective);
            }
        });
    }

    @Override
    public void onGridStep(MentalMap mentalMap, GridPosition current, RescueObjective target,
                           GridBumpers bumpers, GridEnergy energy, int steps,
                           PathPlanner planner, List<GridPosition> rescued) {
        long now = System.currentTimeMillis();
        boolean pausedNow = missionContext != null && missionContext.isPaused();
        boolean forceRender = pausedNow
                || steps <= 1
                || (current != null && target != null && current.equals(target.getPosition()));
        if (!forceRender && (now - lastRenderTimestampMs) < MIN_RENDER_INTERVAL_MS) {
            return;
        }
        if (!renderPending.compareAndSet(false, true)) {
            return;
        }
        lastRenderTimestampMs = now;

        int minX = mentalMap.getMinX();
        int maxX = mentalMap.getMaxX();
        int minY = mentalMap.getMinY();
        int maxY = mentalMap.getMaxY();

        Map<GridPosition, CellType> cellsCopy;
        Map<GridPosition, Integer> visitsCopy;
        Map<GridPosition, CellType> knownRef = mentalMap.getKnownCells();
        if (current != null && knownRef.size() > MAX_FULL_SNAPSHOT_CELLS && !fullMapView) {
            // En mapas masivos con >35k celdas descubiertas y modo cámara, copiar solo el viewport 91x91
            int halfSpan = 45;
            cellsCopy = new HashMap<>(2048);
            visitsCopy = new HashMap<>(2048);
            for (int y = current.getY() - halfSpan; y <= current.getY() + halfSpan; y++) {
                for (int x = current.getX() - halfSpan; x <= current.getX() + halfSpan; x++) {
                    GridPosition p = new GridPosition(x, y);
                    CellType ct = mentalMap.getCellType(p);
                    if (ct != CellType.UNKNOWN) {
                        cellsCopy.put(p, ct);
                        int v = mentalMap.getVisitCount(p);
                        if (v > 0) {
                            visitsCopy.put(p, v);
                        }
                    }
                }
            }
        } else {
            cellsCopy = new HashMap<>(knownRef);
            visitsCopy = new HashMap<>(mentalMap.getVisitCounts());
        }

        List<GridAction> planCopy = planner.getRemainingPlan();
        int aStarCalls = planner.getReplanCount();
        int expanded = planner.getTotalExpandedNodes();
        String heuristicLabel = planner.getHeuristicModeLabel();
        int coarseStepSnap = planner.getCoarseStep();
        List<int[]> blockedEdgesSnap = planner.getBlockedCoarseEdgesSnapshot();
        List<GridPosition> rescuedCopy = new ArrayList<>(rescued);

        SwingUtilities.invokeLater(() -> {
            try {
                this.snapshotCells = cellsCopy;
                this.snapshotVisits = visitsCopy;
                this.mapMinX = minX;
                this.mapMaxX = maxX;
                this.mapMinY = minY;
                this.mapMaxY = maxY;
                this.agentPosition = current;
                this.currentObjective = target;
                this.plannedActions = planCopy;
                this.snapshotCoarseStep = coarseStepSnap;
                this.snapshotBlockedCoarseEdges = blockedEdgesSnap;
                this.rescuedPositions = rescuedCopy;

                if (current != null && (trajectory.isEmpty() || !trajectory.get(trajectory.size() - 1).equals(current))) {
                    trajectory.add(current);
                    if (trajectory.size() > MAX_TRAJECTORY_POINTS) {
                        trajectory.subList(0, trajectory.size() - MAX_TRAJECTORY_POINTS).clear();
                    }
                }

                lblSteps.setText("Pasos: " + steps);
                lblPlanner.setText(String.format("A*: %d (%d nodos) | %s",
                        aStarCalls, expanded, heuristicLabel));

                if (energy != null && energy.isFinite()) {
                    if (initialEnergy < 0) {
                        initialEnergy = Math.max(1, energy.getRemaining());
                        energyBar.setMaximum(initialEnergy);
                    }
                    energyBar.setValue(Math.max(0, energy.getRemaining()));
                    energyBar.setString("Energía: " + energy.getRemaining() + "/" + initialEnergy);
                } else {
                    energyBar.setMaximum(100);
                    energyBar.setValue(100);
                    energyBar.setString("Energía: ∞");
                }
                canvas.repaint();
            } finally {
                renderPending.set(false);
            }
        });
    }

    @Override
    public void onMissionFinished(boolean success, String summary, RunControl finalControl) {
        SwingUtilities.invokeLater(() -> {
            if (finalControl != null) {
                onRunUpdated(finalControl.getRunId(), finalControl);
            }
            appendDbaEvent((success ? "=== MISIÓN COMPLETADA: " : "=== MISIÓN FINALIZADA CON ERROR: ")
                    + summary + " ===");
        });
    }

    @Override
    public void onAclMessage(String timestamp, String direction, String sender, String receiver,
                             String performative, String conversationId, String content) {
        SwingUtilities.invokeLater(() -> {
            aclCounter++;
            aclTableModel.addRow(new Object[]{
                aclCounter, timestamp, sender + " → " + receiver, performative, conversationId, content
            });
            int lastRow = aclTableModel.getRowCount() - 1;
            if (lastRow >= 0) {
                aclTable.scrollRectToVisible(aclTable.getCellRect(lastRow, 0, true));
            }
        });
    }

    public void appendDbaEvent(String message) {
        SwingUtilities.invokeLater(() -> {
            String ts = LocalTime.now().format(LOG_TIME_FMT);
            dbaLogArea.append("[" + ts + "] " + message + "\n");
            int len = dbaLogArea.getDocument().getLength();
            if (len > MAX_LOG_CHARS) {
                dbaLogArea.replaceRange("", 0, len - (MAX_LOG_CHARS / 2));
                len = dbaLogArea.getDocument().getLength();
            }
            dbaLogArea.setCaretPosition(len);
        });
    }

    private Color stateColor(String state) {
        if (state == null) return new Color(70, 80, 100);
        String s = state.toUpperCase();
        if (s.contains("COMPLETADO") || s.contains("VALIDADO") || s.contains("ACEPTADO")) {
            return new Color(25, 135, 84);
        }
        if (s.contains("ERROR") || s.contains("FALLO") || s.contains("RECHAZ") || s.contains("ABORT")) {
            return new Color(185, 45, 55);
        }
        if (s.contains("NAVEG") || s.contains("TRADUC") || s.contains("GUIANDO") || s.contains("CONVOC")) {
            return new Color(25, 110, 185);
        }
        return new Color(90, 95, 120);
    }

    // =========================================================================
    // LIENZO DE RENDERIZADO DEL GRID 2D
    // =========================================================================

    private final class RescueGridCanvas extends JPanel {

        RescueGridCanvas() {
            setBackground(BG_DARK);
            setPreferredSize(new Dimension(600, 620));
        }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

            int pad = 22;
            int availW = Math.max(100, getWidth() - pad * 2);
            int availH = Math.max(100, getHeight() - pad * 2);

            int viewMinX = mapMinX;
            int viewMaxX = mapMaxX;
            int viewMinY = mapMinY;
            int viewMaxY = mapMaxY;

            if (!fullMapView && agentPosition != null) {
                int halfSpan = 45;
                viewMinX = agentPosition.getX() - halfSpan;
                viewMaxX = agentPosition.getX() + halfSpan;
                viewMinY = agentPosition.getY() - halfSpan;
                viewMaxY = agentPosition.getY() + halfSpan;
            } else if (knownWorldWidth > 0 && knownWorldHeight > 0) {
                viewMinX = 0;
                viewMinY = 0;
                viewMaxX = knownWorldWidth - 1;
                viewMaxY = knownWorldHeight - 1;
            } else {
                viewMinX = Math.min(viewMinX, 0);
                viewMinY = Math.min(viewMinY, 0);
                viewMaxX = Math.max(viewMaxX, viewMinX + 10);
                viewMaxY = Math.max(viewMaxY, viewMinY + 10);
            }

            int cols = Math.max(1, viewMaxX - viewMinX + 1);
            int rows = Math.max(1, viewMaxY - viewMinY + 1);
            double cellSize = Math.min((double) availW / cols, (double) availH / rows);
            int drawW = (int) Math.round(cols * cellSize);
            int drawH = (int) Math.round(rows * cellSize);
            int offsetX = (getWidth() - drawW) / 2;
            int offsetY = (getHeight() - drawH) / 2;

            // Fondo del tablero
            g2.setColor(COLOR_UNKNOWN);
            g2.fillRect(offsetX, offsetY, drawW, drawH);

            // Celdas conocidas
            for (Map.Entry<GridPosition, CellType> entry : snapshotCells.entrySet()) {
                GridPosition pos = entry.getKey();
                if (pos.getX() < viewMinX || pos.getX() > viewMaxX || pos.getY() < viewMinY || pos.getY() > viewMaxY) {
                    continue;
                }
                int px = offsetX + (int) Math.floor((pos.getX() - viewMinX) * cellSize);
                int py = offsetY + (int) Math.floor((pos.getY() - viewMinY) * cellSize);
                int pw = Math.max(1, (int) Math.ceil(cellSize));
                int ph = Math.max(1, (int) Math.ceil(cellSize));

                if (entry.getValue() == CellType.OBSTACLE) {
                    g2.setColor(COLOR_OBSTACLE);
                } else if (entry.getValue() == CellType.FREE) {
                    int v = snapshotVisits.getOrDefault(pos, 0);
                    g2.setColor(v > 0 ? COLOR_VISITED : COLOR_FREE_FRONTIER);
                } else {
                    g2.setColor(COLOR_UNKNOWN);
                }
                g2.fillRect(px, py, pw, ph);
            }

            // Rejilla sutil si las celdas son grandes
            if (cellSize >= 10) {
                g2.setColor(new Color(22, 26, 36, 130));
                for (int c = 0; c <= cols; c++) {
                    int x = offsetX + (int) Math.round(c * cellSize);
                    g2.drawLine(x, offsetY, x, offsetY + drawH);
                }
                for (int r = 0; r <= rows; r++) {
                    int y = offsetY + (int) Math.round(r * cellSize);
                    g2.drawLine(offsetX, y, offsetX + drawW, y);
                }
            }

            // Visualización de bloques y fronteras selladas de BFS-Coarse
            if (showCoarseBlocks && snapshotCoarseStep > 1) {
                int cs = snapshotCoarseStep;
                if (cs * cellSize >= 12) {
                    g2.setColor(COLOR_COARSE_GRID);
                    g2.setStroke(new BasicStroke(1.0f));
                    int firstBlockX = Math.max(0, (viewMinX / cs) * cs);
                    for (int bx = firstBlockX; bx <= viewMaxX + 1; bx += cs) {
                        if (bx >= viewMinX && bx <= viewMaxX + 1) {
                            int px = offsetX + (int) Math.round((bx - viewMinX) * cellSize);
                            g2.drawLine(px, offsetY, px, offsetY + drawH);
                        }
                    }
                    int firstBlockY = Math.max(0, (viewMinY / cs) * cs);
                    for (int by = firstBlockY; by <= viewMaxY + 1; by += cs) {
                        if (by >= viewMinY && by <= viewMaxY + 1) {
                            int py = offsetY + (int) Math.round((by - viewMinY) * cellSize);
                            g2.drawLine(offsetX, py, offsetX + drawW, py);
                        }
                    }
                }

                if (!snapshotBlockedCoarseEdges.isEmpty()) {
                    g2.setColor(COLOR_COARSE_BLOCKED);
                    g2.setStroke(new BasicStroke((float) Math.max(2.0, cellSize * 0.45)));
                    for (int[] edge : snapshotBlockedCoarseEdges) {
                        int x0 = edge[0] * cs;
                        int y0 = edge[1] * cs;
                        int x1 = x0 + cs;
                        int y1 = y0 + cs;
                        int mask = edge[2];
                        if (x1 < viewMinX || x0 > viewMaxX + 1 || y1 < viewMinY || y0 > viewMaxY + 1) {
                            continue;
                        }
                        int px0 = offsetX + (int) Math.round((Math.max(viewMinX, x0) - viewMinX) * cellSize);
                        int px1 = offsetX + (int) Math.round((Math.min(viewMaxX + 1, x1) - viewMinX) * cellSize);
                        int py0 = offsetY + (int) Math.round((Math.max(viewMinY, y0) - viewMinY) * cellSize);
                        int py1 = offsetY + (int) Math.round((Math.min(viewMaxY + 1, y1) - viewMinY) * cellSize);

                        if ((mask & 1) != 0 && y0 >= viewMinY && y0 <= viewMaxY + 1) { // NORTH
                            int py = offsetY + (int) Math.round((y0 - viewMinY) * cellSize);
                            g2.drawLine(px0, py, px1, py);
                        }
                        if ((mask & 2) != 0 && x1 >= viewMinX && x1 <= viewMaxX + 1) { // EAST
                            int px = offsetX + (int) Math.round((x1 - viewMinX) * cellSize);
                            g2.drawLine(px, py0, px, py1);
                        }
                        if ((mask & 4) != 0 && y1 >= viewMinY && y1 <= viewMaxY + 1) { // SOUTH
                            int py = offsetY + (int) Math.round((y1 - viewMinY) * cellSize);
                            g2.drawLine(px0, py, px1, py);
                        }
                        if ((mask & 8) != 0 && x0 >= viewMinX && x0 <= viewMaxX + 1) { // WEST
                            int px = offsetX + (int) Math.round((x0 - viewMinX) * cellSize);
                            g2.drawLine(px, py0, px, py1);
                        }
                    }
                }
            }

            // Trayectoria recorrida
            if (trajectory.size() > 1) {
                g2.setColor(COLOR_TRAIL);
                g2.setStroke(new BasicStroke((float) Math.max(1.5, cellSize * 0.14)));
                Path2D.Double path = new Path2D.Double();
                boolean started = false;
                for (GridPosition p : trajectory) {
                    if (p.getX() < viewMinX || p.getX() > viewMaxX || p.getY() < viewMinY || p.getY() > viewMaxY) {
                        started = false;
                        continue;
                    }
                    double cx = offsetX + (p.getX() - viewMinX + 0.5) * cellSize;
                    double cy = offsetY + (p.getY() - viewMinY + 0.5) * cellSize;
                    if (!started) {
                        path.moveTo(cx, cy);
                        started = true;
                    } else {
                        path.lineTo(cx, cy);
                    }
                }
                g2.draw(path);
            }

            // Plan A* en cola
            if (agentPosition != null && !plannedActions.isEmpty()) {
                g2.setColor(COLOR_PLAN);
                g2.setStroke(new BasicStroke((float) Math.max(1.5, cellSize * 0.18)));
                GridPosition cursor = agentPosition;
                for (GridAction act : plannedActions) {
                    GridPosition next = cursor.neighbor(act);
                    if (cursor.getX() >= viewMinX && cursor.getX() <= viewMaxX
                            && next.getX() >= viewMinX && next.getX() <= viewMaxX
                            && cursor.getY() >= viewMinY && cursor.getY() <= viewMaxY
                            && next.getY() >= viewMinY && next.getY() <= viewMaxY) {
                        int x1 = offsetX + (int) Math.round((cursor.getX() - viewMinX + 0.5) * cellSize);
                        int y1 = offsetY + (int) Math.round((cursor.getY() - viewMinY + 0.5) * cellSize);
                        int x2 = offsetX + (int) Math.round((next.getX() - viewMinX + 0.5) * cellSize);
                        int y2 = offsetY + (int) Math.round((next.getY() - viewMinY + 0.5) * cellSize);
                        g2.drawLine(x1, y1, x2, y2);
                    }
                    cursor = next;
                }
            }

            // Renos ya rescatados
            for (GridPosition rp : rescuedPositions) {
                drawMarker(g2, rp, viewMinX, viewMaxX, viewMinY, viewMaxY, offsetX, offsetY, cellSize,
                        COLOR_RESCUED, "✓");
            }

            // Objetivo activo (Reno o Cabaña)
            if (currentObjective != null && currentObjective.getPosition() != null) {
                Color targetColor = currentObjective.isCabin() ? COLOR_TARGET_CABIN : COLOR_TARGET_REINDEER;
                String sym = currentObjective.isCabin() ? "C" : "R";
                drawMarker(g2, currentObjective.getPosition(), viewMinX, viewMaxX, viewMinY, viewMaxY,
                        offsetX, offsetY, cellSize, targetColor, sym);
            }

            // Agente Buscador
            if (agentPosition != null) {
                drawMarker(g2, agentPosition, viewMinX, viewMaxX, viewMinY, viewMaxY, offsetX, offsetY, cellSize,
                        COLOR_AGENT, "@");
            }

            g2.setColor(PANEL_BORDER);
            g2.setStroke(new BasicStroke(1.2f));
            g2.drawRect(offsetX, offsetY, drawW, drawH);
            g2.dispose();
        }

        private void drawMarker(Graphics2D g2, GridPosition pos, int minX, int maxX, int minY, int maxY,
                                int offsetX, int offsetY, double cellSize, Color color, String label) {
            if (pos.getX() < minX || pos.getX() > maxX || pos.getY() < minY || pos.getY() > maxY) {
                return;
            }
            int d = Math.max(6, (int) Math.round(cellSize * 0.72));
            int cx = offsetX + (int) Math.round((pos.getX() - minX + 0.5) * cellSize);
            int cy = offsetY + (int) Math.round((pos.getY() - minY + 0.5) * cellSize);

            g2.setColor(color);
            g2.fillOval(cx - d / 2, cy - d / 2, d, d);
            g2.setColor(Color.BLACK);
            g2.setStroke(new BasicStroke(1.2f));
            g2.drawOval(cx - d / 2, cy - d / 2, d, d);

            if (d >= 14) {
                g2.setFont(new Font("SansSerif", Font.BOLD, Math.max(9, d / 2)));
                int tw = g2.getFontMetrics().stringWidth(label);
                int th = g2.getFontMetrics().getAscent();
                g2.drawString(label, cx - tw / 2, cy + th / 2 - 1);
            }
        }
    }
}
