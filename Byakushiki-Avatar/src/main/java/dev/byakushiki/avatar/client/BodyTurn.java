package dev.byakushiki.avatar.client;

/** Render-only torso heading. Keep the world-space gaze independent of shoulder movement. */
public final class BodyTurn {
    private double last=Double.NaN,heading,anchor;
    private boolean holding;

    private static double gap(double a,double b) {
        return Math.IEEEremainder(a-b,360);
    }

    public float sample(double seconds,float body,float head,boolean standing) {
        double dt=seconds-last;
        last=seconds;
        if (!(dt>=0 && dt<=.5)) {
            holding=false;
            heading=anchor=body;
            dt=0;
        } else if (dt==0) return (float)heading;

        // Attention can switch the renderer between two torso targets for one fixed gaze.
        // Engage and release at different angles, and let the shoulders follow a wider turn.
        double neck=gap(head,heading);
        if (!standing || Math.abs(neck)<20 || Math.abs(gap(head,body))<12) holding=false;
        else if (!holding && Math.abs(neck)>30) {
            holding=true;
            anchor=heading;
        }
        if (holding) {
            double offset=gap(head,anchor);
            anchor+=offset-Math.clamp(offset,-43,43);
        }
        double target=holding ? anchor : body;
        double step=gap(target,heading);
        double response=standing ? .13 : .045;
        heading+=step*(1-Math.exp(-dt/response));
        return (float)heading;
    }
}
