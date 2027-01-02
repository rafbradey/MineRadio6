package com.mineradio6.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.WorldRenderer;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.util.ResourceLocation;
import org.lwjgl.opengl.GL11;

/**
 * OpenGL/Tessellator 2D drawing helper for MC 1.8.9.
 */
public final class GuiDraw {
	private GuiDraw() {
	}

	public static void fill(int x1, int y1, int x2, int y2, int color) {
		Gui.drawRect(x1, y1, x2, y2, color);
	}

	public static void fillGradient(int left, int top, int right, int bottom, int startColor, int endColor) {
		float f = (float) (startColor >> 24 & 255) / 255.0F;
		float f1 = (float) (startColor >> 16 & 255) / 255.0F;
		float f2 = (float) (startColor >> 8 & 255) / 255.0F;
		float f3 = (float) (startColor & 255) / 255.0F;
		float f4 = (float) (endColor >> 24 & 255) / 255.0F;
		float f5 = (float) (endColor >> 16 & 255) / 255.0F;
		float f6 = (float) (endColor >> 8 & 255) / 255.0F;
		float f7 = (float) (endColor & 255) / 255.0F;
		GlStateManager.disableTexture2D();
		GlStateManager.enableBlend();
		GlStateManager.disableAlpha();
		GlStateManager.tryBlendFuncSeparate(770, 771, 1, 0);
		GlStateManager.shadeModel(7425);
		Tessellator tessellator = Tessellator.getInstance();
		WorldRenderer wr = tessellator.getWorldRenderer();
		wr.begin(7, DefaultVertexFormats.POSITION_COLOR);
		wr.pos(right, top, 0.0D).color(f1, f2, f3, f).endVertex();
		wr.pos(left, top, 0.0D).color(f1, f2, f3, f).endVertex();
		wr.pos(left, bottom, 0.0D).color(f5, f6, f7, f4).endVertex();
		wr.pos(right, bottom, 0.0D).color(f5, f6, f7, f4).endVertex();
		tessellator.draw();
		GlStateManager.shadeModel(7424);
		GlStateManager.disableBlend();
		GlStateManager.enableAlpha();
		GlStateManager.enableTexture2D();
	}

	public static void hLine(int x1, int x2, int y, int color) {
		if (x2 < x1) {
			int t = x1;
			x1 = x2;
			x2 = t;
		}
		Gui.drawRect(x1, y, x2 + 1, y + 1, color);
	}

	public static void vLine(int x, int y1, int y2, int color) {
		if (y2 < y1) {
			int t = y1;
			y1 = y2;
			y2 = t;
		}
		Gui.drawRect(x, y1, x + 1, y2 + 1, color);
	}

	public static void drawBorder(int x, int y, int w, int h, int color) {
		hLine(x, x + w - 1, y, color);
		hLine(x, x + w - 1, y + h - 1, color);
		vLine(x, y, y + h - 1, color);
		vLine(x + w - 1, y, y + h - 1, color);
	}

	public static void drawText(FontRenderer font, String text, int x, int y, int color) {
		if (text == null || text.isEmpty()) {
			return;
		}
		font.drawStringWithShadow(text, (float) x, (float) y, color);
	}

	public static void drawCenteredText(FontRenderer font, String text, int centerX, int y, int color) {
		if (text == null || text.isEmpty()) {
			return;
		}
		int w = font.getStringWidth(text);
		font.drawStringWithShadow(text, (float) (centerX - w / 2), (float) y, color);
	}

	public static void drawTexturedRect(ResourceLocation tex, int x, int y, int w, int h, int argbColor) {
		float a = (float) ((argbColor >>> 24) & 0xFF) / 255.0F;
		float r = (float) ((argbColor >>> 16) & 0xFF) / 255.0F;
		float g = (float) ((argbColor >>> 8) & 0xFF) / 255.0F;
		float b = (float) (argbColor & 0xFF) / 255.0F;
		Minecraft.getMinecraft().getTextureManager().bindTexture(tex);
		GlStateManager.enableTexture2D();
		GlStateManager.enableBlend();
		GlStateManager.tryBlendFuncSeparate(770, 771, 1, 0);
		GlStateManager.color(r, g, b, a);
		Gui.drawModalRectWithCustomSizedTexture(x, y, 0.0F, 0.0F, w, h, (float) w, (float) h);
		GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
		GlStateManager.disableBlend();
	}

	public static void enableScissor(int x1, int y1, int x2, int y2) {
		enableScissor(x1, y1, x2, y2, 1.0F);
	}

	public static void enableScissor(int x1, int y1, int x2, int y2, float uiScale) {
		Minecraft mc = Minecraft.getMinecraft();
		ScaledResolution sr = new ScaledResolution(mc);
		double effScale = sr.getScaleFactor() * (double) uiScale;
		int sx = (int) Math.round(x1 * effScale);
		int sy = mc.displayHeight - (int) Math.round(y2 * effScale);
		int sw = Math.max(0, (int) Math.round((x2 - x1) * effScale));
		int sh = Math.max(0, (int) Math.round((y2 - y1) * effScale));
		GL11.glEnable(GL11.GL_SCISSOR_TEST);
		GL11.glScissor(sx, sy, sw, sh);
	}

	public static void disableScissor() {
		GL11.glDisable(GL11.GL_SCISSOR_TEST);
	}
}
