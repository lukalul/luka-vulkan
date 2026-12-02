package yt.ren.astatine.extension;

import java.util.List;
import net.minecraft.text.Text;

/**
 * luka (2026-12-02): what a sign shows, worked out once per change of its lines (SignRendererMixin). A changed line from
 * the server is a new Text object, so comparing the four objects by identity tells whether anything changed.
 */
public final class SignLines {
	public final Text[] seen = new Text[4];
	@SuppressWarnings("unchecked")
	public final List<Text>[] wrapped = new List[4];
	public final String[] formatted = new String[4];
	public final int[] widths = new int[4];
	public boolean empty;
	private boolean ready;

	/** True when these are still the lines worked out; otherwise forgets them and takes the new ones. */
	public boolean refresh(Text[] lines) {
		if (ready && lines.length == 4 && seen[0] == lines[0] && seen[1] == lines[1] && seen[2] == lines[2] && seen[3] == lines[3]) return true;
		boolean any = false;
		for (int i = 0; i < 4; i++) {
			Text line = i < lines.length ? lines[i] : null;
			seen[i] = line;
			wrapped[i] = null;
			formatted[i] = null;
			widths[i] = -1;
			if (line != null && !line.getString().isEmpty()) any = true;
		}
		empty = !any;
		ready = lines.length == 4;
		return false;
	}

	public interface Holder {
		SignLines astatine$lines();
	}
}
