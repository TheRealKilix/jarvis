package com.jarvis.mobile;

import android.service.notification.NotificationListenerService;
import android.content.ComponentName;
import android.content.Context;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;

import java.util.List;
import java.util.Objects;

public final class MediaSessionControlService extends NotificationListenerService {
    static boolean hasAccess(Context context) {
        String enabledListeners = Settings.Secure.getString(
                context.getContentResolver(), "enabled_notification_listeners");
        String component = new ComponentName(
                context, MediaSessionControlService.class).flattenToString();
        return enabledListeners != null && enabledListeners.contains(component);
    }

    static String control(Context context, String preferredPackage, String command) {
        if (!hasAccess(context)) {
            return "Pour contrôler réellement la lecture, activez « Accès aux notifications » "
                    + "pour JARVIS dans Paramètres → Contrôle Android.";
        }

        try {
            MediaSessionManager manager =
                    (MediaSessionManager) context.getSystemService(Context.MEDIA_SESSION_SERVICE);
            List<MediaController> controllers = manager.getActiveSessions(
                    new ComponentName(context, MediaSessionControlService.class));
            MediaController selected = null;
            for (MediaController controller : controllers) {
                if (!TextUtils.isEmpty(preferredPackage)
                        && !preferredPackage.equals(controller.getPackageName())) {
                    continue;
                }
                PlaybackState state = controller.getPlaybackState();
                if (selected == null) selected = controller;
                if (command.equals("PLAY")
                        && state != null
                        && (state.getState() == PlaybackState.STATE_PAUSED
                                || state.getState() == PlaybackState.STATE_STOPPED)) {
                    selected = controller;
                    break;
                }
                if (!command.equals("PLAY")
                        && state != null
                        && state.getState() == PlaybackState.STATE_PLAYING) {
                    selected = controller;
                    break;
                }
            }
            if (selected == null) {
                return TextUtils.isEmpty(preferredPackage)
                        ? "Aucune session multimédia active sur le téléphone."
                        : "Aucune session multimédia active pour cette application.";
            }

            String previousTrack = currentTrack(selected);
            MediaController.TransportControls controls = selected.getTransportControls();
            switch (command) {
                case "PLAY":
                    controls.play();
                    break;
                case "PAUSE":
                    controls.pause();
                    break;
                case "NEXT":
                    controls.skipToNext();
                    break;
                default:
                    return "Commande de lecture non prise en charge.";
            }
            return awaitCommandConfirmation(selected, command, previousTrack);
        } catch (SecurityException exception) {
            return "Android a refusé le contrôle de la session média. Vérifiez l’accès "
                    + "aux notifications de JARVIS.";
        } catch (RuntimeException exception) {
            return "Impossible de joindre le lecteur multimédia : " + exception.getMessage();
        }
    }

    private static String awaitCommandConfirmation(
            MediaController controller, String command, String previousTrack) {
        long deadline = SystemClock.elapsedRealtime() + 2_500;
        do {
            PlaybackState state = controller.getPlaybackState();
            if (state != null) {
                if (command.equals("PLAY")
                        && state.getState() == PlaybackState.STATE_PLAYING) {
                    return null;
                }
                if (command.equals("PAUSE")
                        && (state.getState() == PlaybackState.STATE_PAUSED
                                || state.getState() == PlaybackState.STATE_STOPPED)) {
                    return null;
                }
                if (command.equals("NEXT")
                        && state.getState() == PlaybackState.STATE_PLAYING) {
                    String track = currentTrack(controller);
                    if (track != null && !Objects.equals(track, previousTrack)) return null;
                }
            }
            try {
                Thread.sleep(125);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                return "La vérification du lecteur a été interrompue; l’action n’est pas confirmée.";
            }
        } while (SystemClock.elapsedRealtime() < deadline);
        return "Le lecteur multimédia n’a pas confirmé l’action. JARVIS ne peut pas garantir "
                + "que la musique a démarré, été mise en pause ou changée.";
    }

    private static String currentTrack(MediaController controller) {
        MediaMetadata metadata = controller.getMetadata();
        if (metadata == null) return null;
        String id = metadata.getString(MediaMetadata.METADATA_KEY_MEDIA_ID);
        if (!TextUtils.isEmpty(id)) return id;
        String title = metadata.getString(MediaMetadata.METADATA_KEY_TITLE);
        return TextUtils.isEmpty(title) ? null : title;
    }
}
