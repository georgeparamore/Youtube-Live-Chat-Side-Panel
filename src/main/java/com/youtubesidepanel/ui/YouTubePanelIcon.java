package com.youtubesidepanel.ui;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;

/**
 * The sidebar navigation icon, drawn in code rather than shipped as a bundled PNG - a simple
 * red rounded rect with a white play triangle is enough to distinguish this panel in the
 * toolbar without using YouTube's actual brand mark (see the README's branding-guidelines
 * note).
 */
public final class YouTubePanelIcon
{
	private YouTubePanelIcon()
	{
	}

	public static BufferedImage create()
	{
		BufferedImage image = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
		Graphics2D g = image.createGraphics();
		g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

		g.setColor(new Color(0xff, 0x00, 0x00));
		g.fillRoundRect(0, 1, 16, 12, 4, 4);

		g.setColor(Color.WHITE);
		g.fillPolygon(new int[]{6, 6, 12}, new int[]{4, 10, 7}, 3);

		g.dispose();
		return image;
	}
}
