import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:upsglam/main.dart';
import 'package:upsglam/models/models.dart';
import 'package:upsglam/screens/auth_screen.dart';
import 'package:upsglam/services/api_client.dart';
import 'package:upsglam/services/realtime_service.dart';
import 'package:upsglam/widgets/before_after_view.dart';

void main() {
  group('Models', () {
    test('AppConfig parses public config payload', () {
      final cfg = AppConfig.fromJson({
        'apiVersion': '1.0.0',
        'supabase': {
          'url': 'http://192.168.1.10:8080/supabase',
          'anonKey': 'anon-123',
          'realtimeUrl': 'ws://192.168.1.10:8080/supabase/realtime/v1/websocket',
        },
        'images': {
          'maxLongSidePx': 1920,
          'jpegQuality': 85,
          'maxUploadBytes': 16777216,
          'accepted': ['image/jpeg', 'image/png'],
          'avatarMaxBytes': 2097152,
        },
        'processing': {
          'suggestedPollMs': [100, 200],
          'timeoutSeconds': 120,
        },
        'limits': {
          'captionMax': 500,
          'commentMax': 500,
          'defaultPageSize': 20,
          'maxPageSize': 50,
        },
      }, 'http://localhost:8080');

      expect(cfg.apiVersion, '1.0.0');
      expect(cfg.supabase.anonKey, 'anon-123');
      expect(cfg.images.maxLongSidePx, 1920);
      expect(cfg.processing.timeoutSeconds, 120);
      expect(cfg.limits.captionMax, 500);
    });

    test('FilterInfo parses enum and range params with defaults', () {
      final media = FilterInfo.fromJson({
        'code': 'media',
        'name': 'Suavizado',
        'description': 'Box blur',
        'kind': 'convolution',
        'params': {
          'mask': {
            'type': 'enum',
            'values': [3, 9, 21],
            'default': 3,
            'label': 'Intensidad',
          },
        },
      });
      expect(media.defaultParams(), {'mask': 3});
      expect(media.kindLabel, 'Convolución');

      final ups = FilterInfo.fromJson({
        'code': 'ups',
        'name': 'Efecto UPS',
        'description': 'Duotono y logo',
        'kind': 'composition',
        'params': {
          'intensity': {
            'type': 'range',
            'min': 0,
            'max': 1,
            'step': 0.1,
            'default': 0.8,
            'label': 'Intensidad',
          },
        },
      });
      expect(ups.defaultParams(), {'intensity': 0.8});
      expect(ups.kindLabel, 'Composición');
    });

    test('JobDto parses metrics and error', () {
      final done = JobDto.fromJson({
        'id': 'job-1',
        'status': 'DONE',
        'filter': 'sepia',
        'params': {'intensity': 0.5},
        'resultUrl': 'http://localhost:8080/res.jpg',
        'metrics': {
          'launched': true,
          'width': 1280,
          'height': 720,
          'blockX': 16,
          'blockY': 16,
          'gridX': 80,
          'gridY': 45,
          'totalThreads': 921600,
          'kernelMs': 1.42,
          'gpuName': 'NVIDIA RTX',
          'unit': 'ms',
        },
      });
      expect(done.isDone, isTrue);
      expect(done.metrics?.launched, isTrue);
      expect(done.metrics?.kernelMs, 1.42);

      final rejected = JobDto.fromJson({
        'id': 'job-2',
        'status': 'REJECTED',
        'filter': 'media',
        'error': {'code': 'cola_llena', 'message': 'Servidor ocupado'},
      });
      expect(rejected.isFailed, isTrue);
      expect(rejected.errorCode, 'cola_llena');
      expect(rejected.errorMessage, 'Servidor ocupado');
    });

    test('RealtimeEvent parses postgres_changes payload', () {
      final evt = RealtimeEvent.fromPayload({
        'table': 'likes',
        'type': 'DELETE',
        'record': null,
        'old_record': {'post_id': 'p1', 'user_id': 'u1'},
      });
      expect(evt.table, 'likes');
      expect(evt.type, 'DELETE');
      expect(evt.oldRecord['post_id'], 'p1');
    });
  });

  group('Widgets', () {
    testWidgets('UPS Glam renders root page', (WidgetTester tester) async {
      await tester.pumpWidget(UpsGlamApp(api: ApiClient('http://localhost:8080')));
      await tester.pump();
      expect(find.byType(Scaffold), findsOneWidget);
    });

    testWidgets('AuthScreen toggles between login and register', (WidgetTester tester) async {
      await tester.pumpWidget(
        MaterialApp(
          home: AuthScreen(
            api: ApiClient('http://localhost:8080'),
            onAuthenticated: () {},
          ),
        ),
      );

      expect(find.text('Iniciar sesión'), findsOneWidget);
      expect(find.text('Entrar'), findsOneWidget);

      await tester.tap(find.text('¿No tienes cuenta? Crear cuenta'));
      await tester.pumpAndSettle();

      expect(find.text('Crear cuenta'), findsOneWidget);
      expect(find.text('Registrarse'), findsOneWidget);
      expect(find.text('Usuario'), findsOneWidget);
    });

    testWidgets('BeforeAfterView renders empty placeholder and metrics card', (WidgetTester tester) async {
      await tester.pumpWidget(
        const MaterialApp(
          home: Scaffold(
            body: SingleChildScrollView(
              child: Column(
                children: [
                  BeforeAfterView(),
                  GpuMetricsCard(
                    metrics: GpuMetrics(
                      launched: true,
                      width: 800,
                      height: 600,
                      totalThreads: 480000,
                      kernelMs: 2.1,
                    ),
                  ),
                ],
              ),
            ),
          ),
        ),
      );
      expect(find.text('Elige una foto para aplicar un filtro GPU'), findsOneWidget);
      expect(find.text('Métricas GPU · 2.10 ms'), findsOneWidget);
    });
  });
}
