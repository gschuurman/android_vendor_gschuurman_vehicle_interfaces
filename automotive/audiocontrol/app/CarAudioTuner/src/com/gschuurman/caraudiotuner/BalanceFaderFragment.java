package com.gschuurman.caraudiotuner;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.fragment.app.Fragment;

/**
 * Balance (left/right) and fader (rear/front) of the speakers on one pad of the car's seats
 * (BalanceFaderPadView), with step arrows and a centre button. Every change goes to the audio HAL
 * right away and is shown as text; the HAL persists it.
 */
public final class BalanceFaderFragment extends Fragment {
    private static final int STEPS = CarAudioParams.BALANCE_FADER_STEPS;

    private CarAudioParams mParams;
    private BalanceFaderPadView mPad;
    private TextView mPosition;
    private int mBalance, mFader;

    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_balance_fader, container, false);
    }

    @Override
    public void onViewCreated(View view, Bundle savedInstanceState) {
        mParams = new CarAudioParams(requireContext());
        mPad = view.findViewById(R.id.pad);
        mPosition = view.findViewById(R.id.position);
        mPad.setOnChangeListener(this::apply);
        view.findViewById(R.id.center).setOnClickListener(v -> apply(0, 0));
        view.findViewById(R.id.left).setOnClickListener(v -> apply(mBalance - 1, mFader));
        view.findViewById(R.id.right).setOnClickListener(v -> apply(mBalance + 1, mFader));
        view.findViewById(R.id.front).setOnClickListener(v -> apply(mBalance, mFader + 1));
        view.findViewById(R.id.rear).setOnClickListener(v -> apply(mBalance, mFader - 1));
    }

    @Override
    public void onResume() {
        super.onResume();
        // The HAL is the source of truth; show its current values.
        show(Math.round(mParams.get(CarAudioParams.BALANCE, 0) * STEPS),
                Math.round(mParams.get(CarAudioParams.FADER, 0) * STEPS));
    }

    private void apply(int balance, int fader) {
        balance = Math.max(-STEPS, Math.min(STEPS, balance));
        fader = Math.max(-STEPS, Math.min(STEPS, fader));
        if (balance != mBalance) mParams.set(CarAudioParams.BALANCE, (float) balance / STEPS);
        if (fader != mFader) mParams.set(CarAudioParams.FADER, (float) fader / STEPS);
        // Show what the HAL has now, so a refused value doesn't look applied.
        show(Math.round(mParams.get(CarAudioParams.BALANCE, 0) * STEPS),
                Math.round(mParams.get(CarAudioParams.FADER, 0) * STEPS));
    }

    private void show(int balance, int fader) {
        mBalance = balance;
        mFader = fader;
        mPad.setPosition(balance, fader);
        mPosition.setText(getString(R.string.balance_fader_position,
                describe(balance, R.string.balance_left, R.string.balance_right),
                describe(fader, R.string.fader_rear, R.string.fader_front)));
    }

    private String describe(int value, int negativeRes, int positiveRes) {
        if (value == 0) return getString(R.string.centered);
        final int percent = Math.abs(value) * 100 / STEPS;
        return getString(value < 0 ? negativeRes : positiveRes, percent);
    }
}
