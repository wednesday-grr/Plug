package androidx.preference

import android.content.Context
import android.util.AttributeSet
import android.widget.TextView
import com.siw.plug.logic.utils.automix.BeatGridConfidenceSetting

/** SeekBar stored as whole percent that shows its value as a 0.10–0.95 confidence. */
class ConfidenceSeekBarPreference(
    context: Context, attrs: AttributeSet?
) : SeekBarPreference(context, attrs) {
    override fun updateLabelValue(value: Int) {
        (textViewField.get(this) as TextView?)?.text = BeatGridConfidenceSetting.format(value)
    }

    private val textViewField by lazy {
        SeekBarPreference::class.java.getDeclaredField("mSeekBarValueTextView").apply {
            isAccessible = true
        }
    }
}
