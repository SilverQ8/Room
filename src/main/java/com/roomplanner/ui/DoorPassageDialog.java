package com.roomplanner.ui;

import com.roomplanner.model.Furniture;
import com.roomplanner.model.Opening;
import com.roomplanner.model.Plan;

import javax.swing.*;
import javax.swing.border.CompoundBorder;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.geom.RoundRectangle2D;
import java.util.List;

/**
 * 문 통과 판정표와 2D·3D 반입 시뮬레이션을 하나의 창 안에서 토글하며 볼 수 있는 통합 다이얼로그.
 */
public class DoorPassageDialog extends JDialog {

    private static final Color TOP_BG = new Color(0x14, 0x18, 0x20);
    private static final Color TRACK_BG = new Color(0x0d, 0x11, 0x17);
    private static final Color BORDER_COLOR = new Color(0x38, 0x41, 0x4d);
    private static final Color ACTIVE_BG = new Color(0x1f, 0x6f, 0xeb);
    private static final Color ACTIVE_BORDER = new Color(0x58, 0xa6, 0xff);
    private static final Color HOVER_BG = new Color(0x21, 0x28, 0x34);
    private static final Color TEXT_LIGHT = new Color(0xe6, 0xed, 0xf3);
    private static final Color TEXT_MUTED = new Color(0x8b, 0x94, 0x9e);

    private final Plan plan;
    private final List<Furniture> furnitures;
    private final List<Opening> doors;
    private final Furniture initialFurniture;
    private final Opening initialDoor;

    private final JPanel bodyHost = new JPanel(new BorderLayout());
    private final JToggleButton tableToggle;
    private final JToggleButton simToggle;

    private final DoorPassageCheckDialog tableView;
    private PassageSimulationDialog simView;
    private boolean simulationMode = false;

    public DoorPassageDialog(JFrame parent, Plan plan, List<Furniture> furnitures, List<Opening> doors,
                             Furniture initialFurniture, Opening initialDoor, boolean startInSimulation) {
        super(parent, "가구 문 통과 검사 — 판정표 · 2D/3D 반입 시뮬레이션", true);
        this.plan = plan;
        this.furnitures = furnitures;
        this.doors = doors;
        this.initialFurniture = initialFurniture;
        this.initialDoor = initialDoor;

        setSize(1220, 820);
        setMinimumSize(new Dimension(960, 660));
        setLocationRelativeTo(parent);
        setLayout(new BorderLayout());
        getContentPane().setBackground(TOP_BG);
        bodyHost.setBackground(TOP_BG);

        tableToggle = createSegmentToggle("문 통과 판정표");
        simToggle = createSegmentToggle("반입 시뮬레이션 (2D + 3D)");

        ButtonGroup group = new ButtonGroup();
        group.add(tableToggle);
        group.add(simToggle);

        tableView = DoorPassageCheckDialog.createEmbedded(
                plan, furnitures, doors, initialFurniture, initialDoor,
                this::showSimulationMode,
                this::closeCleanly);

        tableToggle.addActionListener(e -> showTableMode());
        simToggle.addActionListener(e -> showSimulationMode());

        add(buildTopToggleBar(), BorderLayout.NORTH);
        add(bodyHost, BorderLayout.CENTER);

        if (startInSimulation) {
            showSimulationMode(initialFurniture, initialDoor);
        } else {
            showTableMode();
        }

        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                cleanupViews();
            }
        });
    }

    private JPanel buildTopToggleBar() {
        JPanel bar = new JPanel(new BorderLayout(12, 0));
        bar.setBackground(TOP_BG);
        bar.setBorder(new CompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, BORDER_COLOR),
                new EmptyBorder(10, 18, 10, 18)
        ));

        // 세그먼트 토글 트랙
        JPanel track = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 3)) {
            @Override
            protected void paintComponent(Graphics g0) {
                Graphics2D g = (Graphics2D) g0.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                Shape rr = new RoundRectangle2D.Float(0.5f, 0.5f, getWidth() - 1f, getHeight() - 1f, 10f, 10f);
                g.setColor(TRACK_BG);
                g.fill(rr);
                g.setColor(BORDER_COLOR);
                g.draw(rr);
                g.dispose();
                super.paintComponent(g0);
            }
        };
        track.setOpaque(false);
        track.add(tableToggle);
        track.add(simToggle);

        JLabel guideLbl = new JLabel("판정표와 2D·3D 반입 시뮬레이션을 한 창에서 토글하며 확인할 수 있습니다");
        guideLbl.setFont(new Font("Malgun Gothic", Font.PLAIN, 12));
        guideLbl.setForeground(TEXT_MUTED);

        bar.add(track, BorderLayout.WEST);
        bar.add(guideLbl, BorderLayout.EAST);
        return bar;
    }

    public void showTableMode() {
        simulationMode = false;
        tableToggle.setSelected(true);
        if (simView != null) {
            simView.stopPlayback();
        }
        bodyHost.removeAll();
        bodyHost.add(tableView.getRootPanel(), BorderLayout.CENTER);
        bodyHost.revalidate();
        bodyHost.repaint();
    }

    public void showSimulationMode() {
        Furniture selF = tableView != null ? tableView.getSelectedFurniture() : initialFurniture;
        Opening selD = tableView != null ? tableView.getSelectedFocusDoor() : initialDoor;
        showSimulationMode(selF, selD);
    }

    public void showSimulationMode(Furniture targetFurn, Opening targetDoor) {
        simulationMode = true;
        simToggle.setSelected(true);
        Furniture initF = targetFurn != null ? targetFurn : initialFurniture;
        Opening initD = targetDoor != null ? targetDoor : initialDoor;

        if (simView == null) {
            simView = PassageSimulationDialog.createEmbedded(
                    plan, furnitures, doors, initF, initD,
                    this::showTableMode,
                    this::closeCleanly);
        } else {
            simView.selectTarget(initF, initD);
        }
        bodyHost.removeAll();
        bodyHost.add(simView.getRootPanel(), BorderLayout.CENTER);
        bodyHost.revalidate();
        bodyHost.repaint();
        simView.onEmbeddedShown();
    }

    public boolean isSimulationMode() {
        return simulationMode;
    }

    public PassageSimulationDialog getSimulationView() {
        return simView;
    }

    private void closeCleanly() {
        cleanupViews();
        dispose();
    }

    private void cleanupViews() {
        if (simView != null) {
            simView.stopPlayback();
            simView.dispose();
        }
        if (tableView != null) {
            tableView.dispose();
        }
    }

    private static JToggleButton createSegmentToggle(String text) {
        Font plainFont = new Font("Malgun Gothic", Font.PLAIN, 12);
        Font boldFont = new Font("Malgun Gothic", Font.BOLD, 12);
        JToggleButton b = new JToggleButton(text) {
            @Override
            public Dimension getPreferredSize() {
                Dimension d = super.getPreferredSize();
                Font cur = getFont();
                int extra = 6;
                if (cur != null && !cur.isBold() && getText() != null) {
                    extra += Math.max(0, getFontMetrics(boldFont).stringWidth(getText())
                            - getFontMetrics(cur).stringWidth(getText()));
                }
                d.width += extra;
                return d;
            }

            @Override
            protected void paintComponent(Graphics g0) {
                Graphics2D g = (Graphics2D) g0.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                boolean sel = isSelected();
                boolean hover = getModel().isRollover();
                Shape rr = new RoundRectangle2D.Float(0.5f, 0.5f, getWidth() - 1f, getHeight() - 1f, 8f, 8f);
                if (sel) {
                    g.setColor(ACTIVE_BG);
                    g.fill(rr);
                    g.setColor(ACTIVE_BORDER);
                    g.draw(rr);
                } else if (hover) {
                    g.setColor(HOVER_BG);
                    g.fill(rr);
                }
                g.dispose();
                super.paintComponent(g0);
            }
        };
        b.setFocusable(false);
        b.setContentAreaFilled(false);
        b.setOpaque(false);
        b.setRolloverEnabled(true);
        b.setBorder(new EmptyBorder(6, 16, 6, 16));
        b.setFont(plainFont);
        b.setForeground(TEXT_MUTED);
        b.addItemListener(e -> {
            boolean sel = b.isSelected();
            b.setFont(sel ? boldFont : plainFont);
            b.setForeground(sel ? Color.WHITE : TEXT_LIGHT);
        });
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        return b;
    }
}
