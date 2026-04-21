package com.example.distribuidoraapp;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import android.Manifest;
import android.animation.ValueAnimator;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.pm.PackageManager;
import android.location.Location;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.SoundPool;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import com.google.android.gms.location.FusedLocationProviderClient;
import com.google.android.gms.location.LocationCallback;
import com.google.android.gms.location.LocationRequest;
import com.google.android.gms.location.LocationResult;
import com.google.android.gms.location.LocationServices;
import com.google.android.gms.location.Priority;
import com.google.android.gms.maps.model.LatLng;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

import java.util.Locale;

public class MainActivity extends AppCompatActivity {

    private static final String TAG = "MainActivity";
    private static final int LOCATION_PERMISSION_REQUEST_CODE = 1;

    // Views
    private TextView temperatureValue;
    private EditText purchaseAmountEditText;
    private TextView distanceValue;
    private TextView resultValue;

    // Firebase
    private DatabaseReference databaseReference;

    // Ubicación
    private FusedLocationProviderClient fusedLocationClient;
    private LocationCallback locationCallback;
    private LocationRequest locationRequest;
    private final LatLng plazaDeArmas = new LatLng(-33.4378, -70.6505); // Plaza de Armas de Santiago
    private double distanceInKm = 0;
    private boolean locationUpdatesStarted = false;

    // Para reproducir sonidos
    private MediaPlayer mediaPlayer;
    private SoundPool soundPool;
    private int alarmSoundId;
    private boolean isAlarmPlaying = false;

    // Para la alerta visual
    private AlertDialog alertDialog;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        // Inicializar vistas
        temperatureValue = findViewById(R.id.temperatureValue);
        purchaseAmountEditText = findViewById(R.id.purchaseAmountEditText);
        distanceValue = findViewById(R.id.distanceValue);
        resultValue = findViewById(R.id.resultValue);
        Button calculateButton = findViewById(R.id.calculateButton);

        // Inicializar Firebase
        databaseReference = FirebaseDatabase.getInstance().getReference("temperatura");

        // Inicializar ubicación
        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this);
        createLocationRequest();
        createLocationCallback();

        // Inicializar sistema de sonido
        initSoundSystem();

        // Configurar escucha para la temperatura
        setupTemperatureListener();

        // Establecer valor predeterminado para la distancia (por si falla la ubicación)
        useDefaultLocation();

        // Verificar y solicitar permisos de ubicación
        checkLocationPermission();

        // Configurar botón de cálculo usando lambda
        calculateButton.setOnClickListener(v -> calculateDeliveryCost());
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            startLocationUpdates();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        stopLocationUpdates();
        stopAlarmSound();

        // Cerrar el diálogo de alerta si existe
        if (alertDialog != null && alertDialog.isShowing()) {
            alertDialog.dismiss();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        // Liberar recursos
        releaseMediaPlayer();
        if (soundPool != null) {
            soundPool.release();
            soundPool = null;
        }
    }

    private void initSoundSystem() {
        // Inicializar MediaPlayer para alarma
        mediaPlayer = MediaPlayer.create(this, R.raw.alarm);
        if (mediaPlayer != null) {
            mediaPlayer.setLooping(false);
        }

        // Inicializar SoundPool
        AudioAttributes audioAttributes = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();

        soundPool = new SoundPool.Builder()
                .setMaxStreams(1)
                .setAudioAttributes(audioAttributes)
                .build();

        // Cargar el sonido de alarma
        alarmSoundId = soundPool.load(this, R.raw.alarm, 1);
    }

    private void playAlarmSound() {
        if (isAlarmPlaying) {
            return; // Ya está sonando
        }

        isAlarmPlaying = true;

        // Intentar reproducir con MediaPlayer primero
        if (mediaPlayer != null) {
            try {
                if (!mediaPlayer.isPlaying()) {
                    mediaPlayer.start();
                    // Detener después de 3 segundos
                    new Handler(Looper.getMainLooper()).postDelayed(this::stopAlarmSound, 3000);
                }
            } catch (Exception e) {
                Log.e(TAG, "Error al reproducir sonido con MediaPlayer: " + e.getMessage());
                // Si falla, intentar con SoundPool
                playWithSoundPool();
            }
        } else {
            // Si MediaPlayer no está disponible, usar SoundPool
            playWithSoundPool();
        }
    }

    private void playWithSoundPool() {
        if (soundPool != null) {
            soundPool.play(alarmSoundId, 1.0f, 1.0f, 1, 0, 1.0f);
            // El sonido se detendrá automáticamente, pero actualizamos el estado después de un tiempo
            new Handler(Looper.getMainLooper()).postDelayed(() -> isAlarmPlaying = false, 3000);
        }
    }

    private void stopAlarmSound() {
        if (mediaPlayer != null && mediaPlayer.isPlaying()) {
            mediaPlayer.pause();
            mediaPlayer.seekTo(0);
        }
        isAlarmPlaying = false;
    }

    private void releaseMediaPlayer() {
        if (mediaPlayer != null) {
            if (mediaPlayer.isPlaying()) {
                mediaPlayer.stop();
            }
            mediaPlayer.release();
            mediaPlayer = null;
        }
    }

    private void createLocationRequest() {
        locationRequest = new LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 10000)
                .setWaitForAccurateLocation(false)
                .setMinUpdateIntervalMillis(5000)
                .setMaxUpdateDelayMillis(15000)
                .build();
    }

    private void createLocationCallback() {
        locationCallback = new LocationCallback() {
            @Override
            public void onLocationResult(@NonNull LocationResult locationResult) {
                for (Location location : locationResult.getLocations()) {
                    if (location != null) {
                        // Calcular distancia a la plaza de armas
                        calculateDistanceToPlaza(location.getLatitude(), location.getLongitude());
                        Log.d(TAG, "Location update: " + location.getLatitude() + ", " + location.getLongitude());
                        break; // Solo usamos la primera ubicación
                    }
                }
            }
        };
    }

    private void startLocationUpdates() {
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
                && ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        if (!locationUpdatesStarted) {
            fusedLocationClient.requestLocationUpdates(locationRequest, locationCallback, Looper.getMainLooper());
            locationUpdatesStarted = true;
            Log.d(TAG, "Location updates started");
        }
    }

    private void stopLocationUpdates() {
        if (locationUpdatesStarted) {
            fusedLocationClient.removeLocationUpdates(locationCallback);
            locationUpdatesStarted = false;
            Log.d(TAG, "Location updates stopped");
        }
    }

    private void setupTemperatureListener() {
        databaseReference.addValueEventListener(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (snapshot.exists()) {
                    Double temp = snapshot.getValue(Double.class);
                    if (temp != null) {
                        temperatureValue.setText(String.format(Locale.getDefault(), "%.1f°C", temp));

                        // Verificar si la temperatura está fuera del rango permitido
                        if (temp > 4 || temp < -14) {
                            // Reproducir sonido de alarma
                            playAlarmSound();

                            // Mostrar alerta visual
                            showTemperatureAlert(temp);
                        } else {
                            // Si la temperatura vuelve a la normalidad y hay una alerta activa, cerrarla
                            if (alertDialog != null && alertDialog.isShowing()) {
                                alertDialog.dismiss();
                                stopAlarmSound();
                            }
                        }
                    }
                }
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                Log.e(TAG, "Error al leer temperatura: " + error.getMessage());
                Toast.makeText(MainActivity.this,
                        "Error al leer temperatura",
                        Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void showTemperatureAlert(double temperature) {
        // Detener alertas previas si existen
        if (alertDialog != null && alertDialog.isShowing()) {
            alertDialog.dismiss();
        }

        // Crear un layout personalizado para la alerta
        View alertView = getLayoutInflater().inflate(R.layout.temperature_alert_dialog, null);

        // Configurar el texto de la alerta con la temperatura actual
        TextView alertText = alertView.findViewById(R.id.alert_text);
        alertText.setText(String.format(Locale.getDefault(),
                "¡TEMPERATURA CRÍTICA!\n%.1f°C\n\nLa temperatura está fuera del rango permitido (" +
                        "-14°C a 4°C).\n\nVerifique el sistema de refrigeración inmediatamente.",
                temperature));

        // Crear y mostrar el diálogo de alerta
        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        builder.setView(alertView);
        builder.setCancelable(false); // Fuerza al usuario a interactuar con la alerta
        builder.setPositiveButton("ENTENDIDO", (dialog, which) -> {
            // Detener el sonido de alarma cuando se cierra la alerta
            stopAlarmSound();
            dialog.dismiss();
        });

        // Mostrar la alerta
        alertDialog = builder.create();

        // Configurar el fondo si existe el recurso
        try {
            alertDialog.getWindow().setBackgroundDrawableResource(R.drawable.alert_background);
        } catch (Exception e) {
            Log.e(TAG, "Error setting alert background: " + e.getMessage());
        }

        alertDialog.show();

        // Hacer vibrar el botón "ENTENDIDO" para llamar más la atención
        try {
            Button positiveButton = alertDialog.getButton(DialogInterface.BUTTON_POSITIVE);
            if (positiveButton != null) {
                // Configurar el color del botón manualmente
                positiveButton.setTextColor(getResources().getColor(android.R.color.holo_red_dark));
                positiveButton.setTextSize(16);

                // Crear animación de pulso usando ValueAnimator
                ValueAnimator pulseAnimator = ValueAnimator.ofFloat(0.8f, 1.0f);
                pulseAnimator.setDuration(500);
                pulseAnimator.setRepeatCount(ValueAnimator.INFINITE);
                pulseAnimator.setRepeatMode(ValueAnimator.REVERSE);
                pulseAnimator.addUpdateListener(animation -> {
                    float value = (float) animation.getAnimatedValue();
                    positiveButton.setScaleX(value);
                    positiveButton.setScaleY(value);
                });
                pulseAnimator.start();
            }
        } catch (Exception e) {
            Log.e(TAG, "Error animating button: " + e.getMessage());
        }
    }

    private void checkLocationPermission() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
                || ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {

            // Si ya se denegaron los permisos anteriormente, muestra una explicación
            if (ActivityCompat.shouldShowRequestPermissionRationale(this, Manifest.permission.ACCESS_FINE_LOCATION)) {
                Toast.makeText(this, "Esta aplicación necesita acceso a tu ubicación para calcular la distancia", Toast.LENGTH_LONG).show();
            }

            ActivityCompat.requestPermissions(this,
                    new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION},
                    LOCATION_PERMISSION_REQUEST_CODE);
        } else {
            // Si ya tenemos permisos, intentamos primero getLastLocation y luego iniciamos actualizaciones
            getLastKnownLocation();
            startLocationUpdates();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == LOCATION_PERMISSION_REQUEST_CODE) {
            // Verifica si los permisos fueron concedidos
            boolean allGranted = true;
            if (grantResults.length > 0) {
                for (int result : grantResults) {
                    if (result != PackageManager.PERMISSION_GRANTED) {
                        allGranted = false;
                        break;
                    }
                }
            } else {
                allGranted = false;
            }

            if (allGranted) {
                // Permisos concedidos, obtener ubicación
                getLastKnownLocation();
                startLocationUpdates();
            } else {
                // Permisos denegados, usar un valor predeterminado para la distancia
                Toast.makeText(this,
                        "Permisos denegados. Usando distancia predeterminada.",
                        Toast.LENGTH_LONG).show();
            }
        }
    }

    private void getLastKnownLocation() {
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
                && ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            return;
        }

        fusedLocationClient.getLastLocation()
                .addOnSuccessListener(this, location -> {
                    if (location != null) {
                        // Calcular distancia a la plaza de armas
                        calculateDistanceToPlaza(location.getLatitude(), location.getLongitude());
                        Log.d(TAG, "Last known location: " + location.getLatitude() + ", " + location.getLongitude());
                    } else {
                        Log.d(TAG, "Last known location is null, waiting for location updates");
                        // En dispositivos emulados, la última ubicación conocida puede ser nula
                        // No hacemos nada aquí porque las actualizaciones de ubicación se encargarán
                    }
                })
                .addOnFailureListener(e ->
                        Log.e(TAG, "Error getting last location: " + e.getMessage())
                );
    }

    private void calculateDistanceToPlaza(double latitude, double longitude) {
        float[] results = new float[1];
        Location.distanceBetween(
                latitude, longitude,
                plazaDeArmas.latitude, plazaDeArmas.longitude,
                results);

        // Convertir metros a kilómetros
        distanceInKm = results[0] / 1000;
        runOnUiThread(() ->
                distanceValue.setText(String.format(Locale.getDefault(), "%.2f km", distanceInKm))
        );
    }

    private void useDefaultLocation() {
        // Ubicación predeterminada (por ejemplo, a 10 km de la Plaza de Armas)
        distanceInKm = 10.0;
        distanceValue.setText(String.format(Locale.getDefault(), "%.2f km (predeterminado)", distanceInKm));
    }

    private void calculateDeliveryCost() {
        String purchaseAmountStr = purchaseAmountEditText.getText().toString();

        if (purchaseAmountStr.isEmpty()) {
            Toast.makeText(this, "Ingrese el monto de compra", Toast.LENGTH_SHORT).show();
            return;
        }

        try {
            int purchaseAmount = Integer.parseInt(purchaseAmountStr);
            int deliveryCost = calculateDeliveryCostAmount(purchaseAmount, distanceInKm);

            // Mostrar resultado
            resultValue.setText(String.format(Locale.getDefault(), "$%,d", deliveryCost));

        } catch (NumberFormatException e) {
            Toast.makeText(this, "Ingrese un monto válido", Toast.LENGTH_SHORT).show();
        }
    }

    private int calculateDeliveryCostAmount(int purchaseAmount, double distanceInKm) {
        // Aplicar reglas de negocio
        if (purchaseAmount >= 50000) {
            // Despacho gratis si está dentro de 20 km
            if (distanceInKm <= 20) {
                return 0;
            } else {
                // Cobrar tarifa normal por el exceso
                return (int) ((distanceInKm - 20) * 150);
            }
        } else if (purchaseAmount >= 25000) {
            // $150 por km
            return (int) (distanceInKm * 150);
        } else {
            // $300 por km
            return (int) (distanceInKm * 300);
        }
    }
}