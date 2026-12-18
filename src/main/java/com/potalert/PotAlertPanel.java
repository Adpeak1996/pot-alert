package com.potalert;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.GridLayout;
import java.awt.Insets;
import java.awt.Rectangle;
import java.awt.Window;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JList;
import javax.swing.Scrollable;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JSlider;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingUtilities;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.ui.ColorScheme;
import net.runelite.client.ui.FontManager;
import net.runelite.client.ui.PluginPanel;
import net.runelite.client.util.Filepath;

class PotAlertPanel extends PluginPanel
{
	private static final String SETTINGS_SOUND = "Settings sound";
	private static final String OPEN = "<html><body style='width: 140px'>";
	private static final String CLOSE = "</body></html>";

	private static final String INTRO = OPEN
		+ "<font size='+1' color='#ff981f'><b>Pot Alert</b></font><br>"
		+ "Your screen glows in the pot's color with a sound when it's time to drink."
		+ CLOSE;

	private static final String TEST_HELP = OPEN
		+ "Pick a pot to see and hear its warning."
		+ CLOSE;

	private static final String HOW = OPEN
		+ "&bull; Warns once, then goes quiet<br>"
		+ "&bull; Ready again once you drink<br>"
		+ "&bull; Only pots in your inventory<br>"
		+ "&bull; Only boosts you've actually drunk"
		+ CLOSE;

	private static final String WARNS = OPEN
		+ "<b>Boosts:</b> at your <i>Resip at level</i><br>"
		+ "<b>Timed pots:</b> before they run out<br>"
		+ "<b>Prayer:</b> at your <i>Alert at prayer</i><br>"
		+ "<b>Surge:</b> when it's off cooldown and your spec is 75% or lower<br>"
		+ "<b>Absorption:</b> at your <i>Alert at absorption</i>, once you've drunk above it<br>"
		+ "<b>Anti-venom, antifire:</b> before they run out, and again when they do"
		+ CLOSE;

	private static final String TIPS = OPEN
		+ "&bull; Want repeats? Set <i>Remind again every</i>. 0 is one warning only. How many times is in <i>Advanced</i><br>"
		+ "&bull; Don't need this tab? Turn off <i>Show sidebar tab</i> in <i>Advanced</i><br>"
		+ "&bull; Sound <i>Off</i> is glow only for that pot. <i>Volume</i> 0 mutes everything<br>"
		+ "&bull; <i>Brighten dark potions</i> (on by default) makes dark pots easier to see<br>"
		+ "&bull; <i>Quick settings</i> up top change the same settings as the RuneLite settings page<br>"
		+ "&bull; After a brew or nectar, boosts wait a few seconds so you can repot. Change it in <i>Advanced</i><br>"
		+ "&bull; <i>Match my weapon</i> (off by default) only warns for the style you're using<br>"
		+ "&bull; Skilling pots still warn with <i>Only in combat</i> on<br>"
		+ "&bull; Raid pots count as their normal versions<br>"
		+ "&bull; Moonlight potions count for prayer. Turn on super combat or defence in the <i>Moonlight</i> section"
		+ CLOSE;

	private static final String CUSTOM_HELP = OPEN
		+ "Click <i>Add</i> to pick .wav files, then choose one for any pot."
		+ CLOSE;

	private final PotAlertPlugin plugin;
	private final ConfigManager configManager;
	private final Map<AlertType, JComboBox<String>> pickers = new EnumMap<>(AlertType.class);
	private boolean loading;
	private final JCheckBox glowBox = checkBox("Screen glow");
	private final JCheckBox outlineBox = checkBox("Inventory outline");
	private final JCheckBox combatBox = checkBox("Only in combat");
	private final JSlider volumeSlider = new JSlider(0, 100, 50);
	private final JLabel volumeLabel = new JLabel();
	private boolean loadingQuick;

	PotAlertPanel(PotAlertPlugin plugin, ConfigManager configManager)
	{
		super(false);
		this.plugin = plugin;
		this.configManager = configManager;

		setLayout(new BorderLayout());
		setBackground(ColorScheme.DARK_GRAY_COLOR);

		JPanel content = new WidthTrackingPanel();
		content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
		content.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
		content.setBackground(ColorScheme.DARK_GRAY_COLOR);

		content.add(left(new JLabel(INTRO)));
		content.add(gap());

		JPanel testBody = section(content, "Test", true);
		testBody.add(left(new JLabel(TEST_HELP)));
		testBody.add(smallGap());
		JPanel testRow = new JPanel(new BorderLayout(4, 0));
		testRow.setOpaque(false);
		JComboBox<String> testPicker = new JComboBox<>();
		testPicker.setFocusable(false);
		for (AlertType type : AlertType.values())
		{
			testPicker.addItem(type.getLabel());
		}
		JButton test = button("Test");
		test.addActionListener(e -> plugin.preview(AlertType.values()[testPicker.getSelectedIndex()]));
		testRow.add(testPicker, BorderLayout.CENTER);
		testRow.add(test, BorderLayout.EAST);
		testBody.add(left(testRow));

		JPanel quickBody = section(content, "Quick settings", true);
		glowBox.addActionListener(e -> setQuick("showGlow", glowBox.isSelected()));
		outlineBox.addActionListener(e -> setQuick("highlightInventory", outlineBox.isSelected()));
		combatBox.addActionListener(e -> setQuick("onlyInCombat", combatBox.isSelected()));
		quickBody.add(left(glowBox));
		quickBody.add(left(outlineBox));
		quickBody.add(left(combatBox));
		quickBody.add(smallGap());
		volumeSlider.setOpaque(false);
		volumeSlider.setFocusable(false);
		volumeSlider.addChangeListener(e ->
		{
			volumeLabel.setText("Volume: " + volumeSlider.getValue() + "%");
			if (!loadingQuick && !volumeSlider.getValueIsAdjusting())
			{
				setQuick("volume", volumeSlider.getValue());
			}
		});
		quickBody.add(left(volumeLabel));
		quickBody.add(left(volumeSlider));

		section(content, "How it works", true).add(left(new JLabel(HOW)));
		section(content, "When it warns", false).add(left(new JLabel(WARNS)));
		section(content, "Tips", false).add(left(new JLabel(TIPS)));

		JPanel soundBody = section(content, "Custom sounds", false);
		soundBody.add(left(new JLabel(CUSTOM_HELP)));
		soundBody.add(smallGap());
		JPanel folderRow = new JPanel(new GridLayout(1, 2, 4, 0));
		folderRow.setOpaque(false);
		JButton add = button("Add");
		add.addActionListener(e -> addSounds());
		JButton remove = button("Remove");
		remove.addActionListener(e -> removeSound());
		folderRow.add(add);
		folderRow.add(remove);
		soundBody.add(left(folderRow));
		soundBody.add(smallGap());

		JPanel pickerGrid = new JPanel(new GridLayout(0, 1, 0, 2));
		pickerGrid.setOpaque(false);
		for (AlertType type : AlertType.values())
		{
			JPanel row = new JPanel(new BorderLayout(4, 0));
			row.setOpaque(false);
			JLabel label = new JLabel(type.getLabel());
			label.setPreferredSize(new Dimension(78, 20));
			JComboBox<String> picker = new JComboBox<>();
			picker.setFocusable(false);
			picker.setPrototypeDisplayValue(SETTINGS_SOUND);
			picker.setPreferredSize(new Dimension(96, 22));
			picker.setRenderer(new TruncatingRenderer());
			picker.addActionListener(e -> onPick(type, picker));
			pickers.put(type, picker);
			row.add(label, BorderLayout.WEST);
			row.add(picker, BorderLayout.CENTER);
			pickerGrid.add(row);
		}
		soundBody.add(left(pickerGrid));

		content.add(gap());
		JButton reset = button("Reset all settings");
		reset.addActionListener(e -> confirmReset());
		JPanel resetRow = new JPanel(new BorderLayout());
		resetRow.setOpaque(false);
		resetRow.add(reset, BorderLayout.CENTER);
		content.add(left(resetRow));

		JScrollPane scroll = new JScrollPane(content);
		scroll.setBorder(null);
		scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
		scroll.getVerticalScrollBar().setUnitIncrement(16);
		add(scroll, BorderLayout.CENTER);

		loadPickers();
		loadQuick();
	}

	@Override
	public void onActivate()
	{
		loadPickers();
		loadQuick();
	}

	void loadQuick()
	{
		loadingQuick = true;
		PotAlertConfig config = plugin.getConfig();
		glowBox.setSelected(config.showGlow());
		outlineBox.setSelected(config.highlightInventory());
		combatBox.setSelected(config.onlyInCombat());
		volumeSlider.setValue(config.volume());
		volumeLabel.setText("Volume: " + config.volume() + "%");
		loadingQuick = false;
	}

	private void setQuick(String key, Object value)
	{
		if (!loadingQuick)
		{
			configManager.setConfiguration(PotAlertConfig.GROUP, key, value);
		}
	}

	void loadPickers()
	{
		loading = true;
		List<String> files = wavFiles();
		for (AlertType type : AlertType.values())
		{
			JComboBox<String> picker = pickers.get(type);
			picker.removeAllItems();
			picker.addItem(SETTINGS_SOUND);
			for (String f : files)
			{
				picker.addItem(f);
			}

			String current = plugin.customFile(type);
			if (current != null && files.contains(current))
			{
				picker.setSelectedItem(current);
			}
			else
			{
				picker.setSelectedItem(SETTINGS_SOUND);
			}
		}
		loading = false;
	}

	private void onPick(AlertType type, JComboBox<String> picker)
	{
		if (loading || picker.getSelectedItem() == null)
		{
			return;
		}

		String choice = (String) picker.getSelectedItem();
		String value = SETTINGS_SOUND.equals(choice) ? "" : choice;
		configManager.setConfiguration(PotAlertConfig.GROUP, type.getKey() + "CustomFile", value);
	}

	private void confirmReset()
	{
		Window window = SwingUtilities.getWindowAncestor(this);
		int result = JOptionPane.showOptionDialog(window,
			"Reset all Pot Alert settings to their defaults? This also clears your custom sound picks.",
			"Reset Pot Alert", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE,
			null, new String[]{"Reset", "Cancel"}, "Cancel");
		if (result == JOptionPane.YES_OPTION)
		{
			configManager.setDefaultConfiguration(plugin.getConfig(), true);
			loadPickers();
			loadQuick();
		}
	}

	private void addSounds()
	{
		Filepath dir = plugin.getSoundDir();
		if (dir == null)
		{
			return;
		}

		List<Filepath> picked = new Filepath.Chooser()
			.setIsOpen()
			.setAcceptsFiles()
			.setMultiSelectionEnabled(true)
			.setDialogTitle("Add sounds to Pot Alert")
			.addExtensionFilter("WAV sounds", "wav")
			.showDialog(this);
		if (picked == null)
		{
			return;
		}

		List<String> skipped = new ArrayList<>();
		for (Filepath file : picked)
		{
			if (!file.getFileName().toLowerCase().endsWith(".wav"))
			{
				skipped.add(file.getFileName());
				continue;
			}
			try
			{
				file.copyTo(dir.joinSegment(file.getFileName()), StandardCopyOption.REPLACE_EXISTING);
			}
			catch (Exception e)
			{
				JOptionPane.showMessageDialog(SwingUtilities.getWindowAncestor(this),
					"Couldn't add " + file.getFileName(), "Pot Alert", JOptionPane.WARNING_MESSAGE);
			}
		}
		if (!skipped.isEmpty())
		{
			JOptionPane.showMessageDialog(SwingUtilities.getWindowAncestor(this),
				"Only .wav files can be added. Skipped:\n" + String.join("\n", skipped),
				"Pot Alert", JOptionPane.INFORMATION_MESSAGE);
		}
		loadPickers();
	}

	private void removeSound()
	{
		Filepath dir = plugin.getSoundDir();
		List<String> files = wavFiles();
		Window window = SwingUtilities.getWindowAncestor(this);
		if (dir == null || files.isEmpty())
		{
			JOptionPane.showMessageDialog(window, "You haven't added any sounds yet.", "Pot Alert", JOptionPane.INFORMATION_MESSAGE);
			return;
		}

		JComboBox<String> choice = new JComboBox<>(files.toArray(new String[0]));
		int result = JOptionPane.showConfirmDialog(window, choice, "Remove a sound",
			JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
		if (result != JOptionPane.OK_OPTION || choice.getSelectedItem() == null)
		{
			return;
		}

		String name = (String) choice.getSelectedItem();
		try
		{
			dir.joinSegment(name).deleteIfExists();
		}
		catch (Exception e)
		{
			JOptionPane.showMessageDialog(window, "Couldn't remove " + name, "Pot Alert", JOptionPane.WARNING_MESSAGE);
			return;
		}

		for (AlertType type : AlertType.values())
		{
			if (name.equals(plugin.customFile(type)))
			{
				configManager.setConfiguration(PotAlertConfig.GROUP, type.getKey() + "CustomFile", "");
			}
		}
		loadPickers();
	}

	private List<String> wavFiles()
	{
		List<String> names = new ArrayList<>();
		Filepath dir = plugin.getSoundDir();
		if (dir == null || !dir.exists())
		{
			return names;
		}
		try (Stream<Filepath> files = dir.walk(1))
		{
			files.filter(Filepath::isFile)
				.map(Filepath::getFileName)
				.filter(name -> name.toLowerCase().endsWith(".wav"))
				.sorted(String.CASE_INSENSITIVE_ORDER)
				.forEach(names::add);
		}
		catch (Exception e)
		{
			return names;
		}
		return names;
	}

	private static JCheckBox checkBox(String text)
	{
		JCheckBox box = new JCheckBox(text);
		box.setOpaque(false);
		box.setFocusable(false);
		return box;
	}

	private static JButton button(String text)
	{
		JButton b = new JButton(text);
		b.setFocusable(false);
		b.setMargin(new Insets(2, 2, 2, 2));
		b.setToolTipText(text);
		return b;
	}

	private static class WidthTrackingPanel extends JPanel implements Scrollable
	{
		@Override
		public Dimension getPreferredScrollableViewportSize()
		{
			return getPreferredSize();
		}

		@Override
		public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction)
		{
			return 16;
		}

		@Override
		public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction)
		{
			return visible.height;
		}

		@Override
		public boolean getScrollableTracksViewportWidth()
		{
			return true;
		}

		@Override
		public boolean getScrollableTracksViewportHeight()
		{
			return false;
		}
	}

	private static class TruncatingRenderer extends DefaultListCellRenderer
	{
		private static final int MAX = 14;

		@Override
		public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected, boolean focus)
		{
			String text = value == null ? "" : value.toString();
			String shown = text.length() > MAX ? text.substring(0, MAX - 1) + "\u2026" : text;
			JLabel label = (JLabel) super.getListCellRendererComponent(list, shown, index, selected, focus);
			label.setToolTipText(text);
			return label;
		}
	}

	private static Component gap()
	{
		JPanel gap = new JPanel();
		gap.setBackground(ColorScheme.DARK_GRAY_COLOR);
		gap.setPreferredSize(new Dimension(0, 10));
		gap.setMaximumSize(new Dimension(Integer.MAX_VALUE, 10));
		return gap;
	}

	/**
	 * Adds a section with a clickable header that opens and closes it, like RuneLite's settings.
	 * Returns the body to put things in.
	 */
	private static JPanel section(JPanel parent, String title, boolean open)
	{
		JPanel wrapper = new JPanel(new BorderLayout());
		wrapper.setBackground(ColorScheme.DARKER_GRAY_COLOR);
		wrapper.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 0));

		JLabel header = new JLabel();
		header.setForeground(ColorScheme.BRAND_ORANGE);
		header.setFont(FontManager.getRunescapeBoldFont());
		header.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
		header.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));

		JPanel body = new JPanel();
		body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
		body.setBackground(ColorScheme.DARKER_GRAY_COLOR);
		body.setBorder(BorderFactory.createEmptyBorder(0, 8, 8, 8));
		body.setVisible(open);
		header.setText((open ? "\u25BE  " : "\u25B8  ") + title);

		header.addMouseListener(new MouseAdapter()
		{
			@Override
			public void mouseClicked(MouseEvent e)
			{
				boolean show = !body.isVisible();
				body.setVisible(show);
				header.setText((show ? "\u25BE  " : "\u25B8  ") + title);
				parent.revalidate();
				parent.repaint();
			}
		});

		wrapper.add(header, BorderLayout.NORTH);
		wrapper.add(body, BorderLayout.CENTER);
		parent.add(left(wrapper));
		parent.add(smallGap());
		return body;
	}

	private static Component smallGap()
	{
		JPanel gap = new JPanel();
		gap.setOpaque(false);
		gap.setPreferredSize(new Dimension(0, 6));
		gap.setMaximumSize(new Dimension(Integer.MAX_VALUE, 6));
		return gap;
	}

	private static <T extends javax.swing.JComponent> T left(T c)
	{
		c.setAlignmentX(Component.LEFT_ALIGNMENT);
		return c;
	}
}
